package com.knowledgebase.search.application;

import com.knowledgebase.processing.infrastructure.EmbeddingClient;
import com.knowledgebase.search.api.SearchResult;
import com.knowledgebase.search.infrastructure.ResourceMonitor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Six-tier ranking pipeline (spec Section 7): spell correction, exact phrase, bigram/sequence,
 * bag-of-words keyword, trigram fuzzy, and vector/semantic search — merged via reciprocal rank
 * fusion. No individual tier applies a hard cutoff internally; every tier query is
 * {@code ORDER BY ... LIMIT N} with no {@code WHERE similarity > X} clause, so a weak match on
 * one tier can still surface via another rather than being filtered to zero within that tier.
 * <p>
 * That said, tiers 2-4 (phrase/bigram/bag-of-words) only return rows Postgres's {@code @@}
 * operator considers an actual match — they can't return "filler." Tiers 5-6 (trigram, vector)
 * have no such gate: {@code ORDER BY similarity/distance LIMIT N} always returns N rows from the
 * whole corpus even when the closest chunk is still unrelated to the query. Left unchecked, this
 * lets those two tiers pad the merged result with near-zero-relevance chunks whenever the corpus
 * doesn't have enough genuine matches. To avoid that, {@link #search} keeps a candidate only if
 * it has a genuine lexical hit (tiers 2-4) OR clears {@link #TRIGRAM_FLOOR}/{@link #VECTOR_FLOOR}
 * on tiers 5-6 — so the result count can legitimately come back below {@code topK} instead of
 * being backfilled with noise.
 */
@Service
public class HybridSearchService {

    private static final int CANDIDATE_LIMIT = 20;
    private static final int RRF_K = 60;
    private static final int SPELL_MAX_DISTANCE = 2;
    private static final double TRIGRAM_FLOOR = 0.15;
    private static final double VECTOR_SIMILARITY_FLOOR = 0.35;

    private final JdbcTemplate jdbcTemplate;
    private final EmbeddingClient embeddingClient;
    private final ResourceMonitor resourceMonitor;
    private final ExecutorService searchExecutor;

    public HybridSearchService(JdbcTemplate jdbcTemplate, EmbeddingClient embeddingClient, ResourceMonitor resourceMonitor) {
        this.jdbcTemplate = jdbcTemplate;
        this.embeddingClient = embeddingClient;
        this.resourceMonitor = resourceMonitor;
        int poolSize = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        this.searchExecutor = Executors.newFixedThreadPool(poolSize);
    }

    public List<SearchResult> search(String query, String module, String category, int topK) {
        String correctedQuery = correctSpelling(query);

        List<Callable<List<ChunkRow>>> tiers = List.of(
                () -> exactPhraseMatch(correctedQuery, module, category),
                () -> bigramSequenceMatch(correctedQuery, module, category),
                () -> bagOfWordsMatch(correctedQuery, module, category),
                () -> trigramSimilarity(correctedQuery, module, category),
                () -> vectorSearch(correctedQuery, module, category)
        );

        List<List<ChunkRow>> tierResults = resourceMonitor.isConstrained()
                ? runSequentially(tiers)
                : runConcurrently(tiers);

        Map<UUID, Double> scores = new HashMap<>();
        Map<UUID, ChunkRow> rowsById = new HashMap<>();
        Set<UUID> keywordChunkIds = new HashSet<>();
        Set<UUID> genuineEvidence = new HashSet<>();

        // tiers 0-2 (phrase, bigram, bag-of-words) only return rows Postgres's `@@` operator
        // already considers a real match — any appearance there is genuine evidence on its own.
        for (int tierIndex = 0; tierIndex < 3 && tierIndex < tierResults.size(); tierIndex++) {
            for (ChunkRow row : tierResults.get(tierIndex)) {
                genuineEvidence.add(row.chunkId());
            }
        }
        // tiers 3-4 (trigram, vector) never cut off internally, so a chunk only counts as
        // genuine evidence here if its own raw similarity clears a sensible floor — otherwise
        // it's "least dissimilar of what's left," not an actual match.
        if (tierResults.size() > 3) {
            for (ChunkRow row : tierResults.get(3)) {
                if (row.rawScore() != null && row.rawScore() >= TRIGRAM_FLOOR) {
                    genuineEvidence.add(row.chunkId());
                }
            }
        }
        if (tierResults.size() > 4) {
            for (ChunkRow row : tierResults.get(4)) {
                if (row.rawScore() != null && row.rawScore() >= VECTOR_SIMILARITY_FLOOR) {
                    genuineEvidence.add(row.chunkId());
                }
            }
        }

        for (List<ChunkRow> hits : tierResults) {
            for (int i = 0; i < hits.size(); i++) {
                ChunkRow row = hits.get(i);
                scores.merge(row.chunkId(), 1.0 / (RRF_K + i + 1), Double::sum);
                rowsById.putIfAbsent(row.chunkId(), row);
                if (row.headline() != null) {
                    keywordChunkIds.add(row.chunkId());
                }
            }
        }

        return scores.entrySet().stream()
                .filter(e -> genuineEvidence.contains(e.getKey()))
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(topK)
                .map(e -> {
                    ChunkRow row = rowsById.get(e.getKey());
                    String snippet = keywordChunkIds.contains(row.chunkId()) && row.headline() != null
                            ? row.headline()
                            : firstChars(row.chunkText(), 200);
                    return new SearchResult(row.documentId(), row.documentName(), row.version(), row.pageNumber(), snippet, row.chunkId(), row.chunkText(), e.getValue());
                })
                .toList();
    }

    private List<List<ChunkRow>> runSequentially(List<Callable<List<ChunkRow>>> tiers) {
        List<List<ChunkRow>> results = new ArrayList<>();
        for (Callable<List<ChunkRow>> tier : tiers) {
            results.add(callQuietly(tier));
        }
        return results;
    }

    private List<List<ChunkRow>> runConcurrently(List<Callable<List<ChunkRow>>> tiers) {
        List<CompletableFuture<List<ChunkRow>>> futures = tiers.stream()
                .map(tier -> CompletableFuture.supplyAsync(() -> callQuietly(tier), searchExecutor))
                .toList();
        return futures.stream().map(CompletableFuture::join).toList();
    }

    private List<ChunkRow> callQuietly(Callable<List<ChunkRow>> tier) {
        try {
            return tier.call();
        } catch (Exception e) {
            return List.of();
        }
    }

    // ---- Tier 1: spell correction (applied once, before all other tiers run) ----

    private String correctSpelling(String query) {
        String[] tokens = query.trim().split("\\s+");
        StringBuilder corrected = new StringBuilder();
        for (String token : tokens) {
            String word = token.toLowerCase().replaceAll("[^a-z]", "");
            if (word.isEmpty()) {
                corrected.append(token).append(' ');
                continue;
            }
            Boolean known = jdbcTemplate.query(
                    "SELECT 1 FROM search_vocabulary WHERE word = ? LIMIT 1",
                    ResultSet::next, word
            );
            if (Boolean.TRUE.equals(known)) {
                corrected.append(token).append(' ');
                continue;
            }
            // Classic (Postgres) levenshtein() can't tell "recieve"->"receive" (one adjacent-
            // letter transposition — the single most common human typo pattern, distance 2 in
            // plain Levenshtein but really a single mistake) apart from "france"->"branch" (two
            // unrelated substitutions that coincidentally also total distance 2, but "branch"
            // has nothing to do with "france" — it just appears 532 times in this banking
            // document and won the frequency tiebreak). Seen live: "capital of France" silently
            // became "capital of branch" with no visible sign the query had been rewritten, and
            // matched hundreds of irrelevant chunks. Casting a slightly wider net via Postgres
            // (cheap, index-friendly) then re-scoring candidates with a transposition-aware
            // (Damerau-Levenshtein) distance in Java separates the two cases correctly.
            List<String> candidates = jdbcTemplate.query(
                    "SELECT word FROM search_vocabulary WHERE levenshtein(word, ?) <= ? " +
                            "ORDER BY levenshtein(word, ?) ASC, frequency DESC LIMIT 20",
                    (rs, i) -> rs.getString("word"), word, SPELL_MAX_DISTANCE, word
            );
            String best = null;
            int bestDistance = Integer.MAX_VALUE;
            for (String candidate : candidates) {
                int distance = damerauLevenshtein(word, candidate);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = candidate;
                }
            }
            boolean accept = best != null && bestDistance <= Math.min(SPELL_MAX_DISTANCE, Math.max(1, word.length() / 4));
            corrected.append(accept ? best : token).append(' ');
        }
        return corrected.toString().trim();
    }

    /** Optimal String Alignment distance: classic Levenshtein plus adjacent-transposition as a
     * single edit, so "recieve"/"receive" scores 1 instead of 2. */
    private int damerauLevenshtein(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }

    // ---- Tier 2: exact phrase match ----

    private List<ChunkRow> exactPhraseMatch(String query, String module, String category) {
        StringBuilder sql = new StringBuilder("""
                SELECT c.id AS chunk_id, c.chunk_text, p.document_id, p.page_number,
                       d.name AS document_name, d.version,
                       ts_headline('english', c.chunk_text, phraseto_tsquery('english', ?), 'StartSel=<b>,StopSel=</b>') AS headline,
                       ts_rank(c.text_search, phraseto_tsquery('english', ?)) AS rank
                FROM chunks c
                JOIN pages p ON c.page_id = p.id
                JOIN documents d ON p.document_id = d.id
                WHERE d.status = 'ready' AND c.text_search @@ phraseto_tsquery('english', ?)
                """);
        List<Object> params = new ArrayList<>(List.of(query, query, query));
        appendFilters(sql, params, module, category);
        sql.append(" ORDER BY rank DESC LIMIT ?");
        params.add(CANDIDATE_LIMIT);
        return jdbcTemplate.query(sql.toString(), this::mapRowWithHeadline, params.toArray());
    }

    // ---- Tier 3: bigram / sequence match ----
    // Uses text_search_simple ('simple' config keeps stopwords like "i"/"am" so short/common
    // words can still participate in an adjacency check) — this is what prevents a lone "i"
    // from over-matching via tier 4, since a single stopword has no bigram partner here.

    private List<ChunkRow> bigramSequenceMatch(String query, String module, String category) {
        String[] words = query.toLowerCase().replaceAll("[^a-z0-9\\s]", "").trim().split("\\s+");
        if (words.length < 2) {
            return List.of();
        }
        int totalBigrams = words.length - 1;
        Map<UUID, Integer> matchCounts = new HashMap<>();
        Map<UUID, ChunkRow> rowsById = new HashMap<>();

        for (int i = 0; i < totalBigrams; i++) {
            String w1 = words[i];
            String w2 = words[i + 1];
            if (w1.isBlank() || w2.isBlank()) continue;
            String tsQuery = w1 + "<->" + w2;

            StringBuilder sql = new StringBuilder("""
                    SELECT c.id AS chunk_id, c.chunk_text, p.document_id, p.page_number,
                           d.name AS document_name, d.version
                    FROM chunks c
                    JOIN pages p ON c.page_id = p.id
                    JOIN documents d ON p.document_id = d.id
                    WHERE d.status = 'ready' AND c.text_search_simple @@ to_tsquery('simple', ?)
                    """);
            List<Object> params = new ArrayList<>(List.of(tsQuery));
            appendFilters(sql, params, module, category);
            sql.append(" LIMIT ?");
            params.add(CANDIDATE_LIMIT);

            try {
                List<ChunkRow> hits = jdbcTemplate.query(sql.toString(), this::mapRow, params.toArray());
                for (ChunkRow row : hits) {
                    matchCounts.merge(row.chunkId(), 1, Integer::sum);
                    rowsById.putIfAbsent(row.chunkId(), row);
                }
            } catch (Exception ignored) {
                // malformed bigram token — skip, other tiers still cover this chunk if relevant
            }
        }

        return matchCounts.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(CANDIDATE_LIMIT)
                .map(e -> rowsById.get(e.getKey()))
                .toList();
    }

    // ---- Tier 4: bag-of-words keyword match, proximity-aware ranking (ts_rank_cd) ----

    private List<ChunkRow> bagOfWordsMatch(String query, String module, String category) {
        StringBuilder sql = new StringBuilder("""
                SELECT c.id AS chunk_id, c.chunk_text, p.document_id, p.page_number,
                       d.name AS document_name, d.version,
                       ts_rank_cd(c.text_search, plainto_tsquery('english', ?)) AS rank,
                       ts_headline('english', c.chunk_text, plainto_tsquery('english', ?), 'StartSel=<b>,StopSel=</b>') AS headline
                FROM chunks c
                JOIN pages p ON c.page_id = p.id
                JOIN documents d ON p.document_id = d.id
                WHERE d.status = 'ready' AND c.text_search @@ plainto_tsquery('english', ?)
                """);
        List<Object> params = new ArrayList<>(List.of(query, query, query));
        appendFilters(sql, params, module, category);
        sql.append(" ORDER BY rank DESC LIMIT ?");
        params.add(CANDIDATE_LIMIT);
        return jdbcTemplate.query(sql.toString(), this::mapRowWithHeadline, params.toArray());
    }

    // ---- Tier 5: trigram similarity — no threshold filter, always ranked ----

    private List<ChunkRow> trigramSimilarity(String query, String module, String category) {
        StringBuilder sql = new StringBuilder("""
                SELECT c.id AS chunk_id, c.chunk_text, p.document_id, p.page_number,
                       d.name AS document_name, d.version,
                       similarity(c.chunk_text, ?) AS score
                FROM chunks c
                JOIN pages p ON c.page_id = p.id
                JOIN documents d ON p.document_id = d.id
                WHERE d.status = 'ready'
                """);
        List<Object> params = new ArrayList<>(List.of(query));
        appendFilters(sql, params, module, category);
        sql.append(" ORDER BY score DESC LIMIT ?");
        params.add(CANDIDATE_LIMIT);
        return jdbcTemplate.query(sql.toString(), this::mapRowWithScore, params.toArray());
    }

    // ---- Tier 6: vector / semantic search ----

    private List<ChunkRow> vectorSearch(String query, String module, String category) {
        float[] queryVector = embeddingClient.embed(List.of(query)).get(0);
        String vectorLiteral = toVectorLiteral(queryVector);

        StringBuilder sql = new StringBuilder("""
                SELECT c.id AS chunk_id, c.chunk_text, p.document_id, p.page_number,
                       d.name AS document_name, d.version,
                       1 - (c.embedding <=> ?::vector) AS score
                FROM chunks c
                JOIN pages p ON c.page_id = p.id
                JOIN documents d ON p.document_id = d.id
                WHERE d.status = 'ready'
                """);
        List<Object> params = new ArrayList<>(List.of(vectorLiteral));
        appendFilters(sql, params, module, category);
        sql.append(" ORDER BY c.embedding <=> ?::vector LIMIT ?");
        params.add(vectorLiteral);
        params.add(CANDIDATE_LIMIT);

        return jdbcTemplate.query(sql.toString(), this::mapRowWithScore, params.toArray());
    }

    // ---- shared helpers ----

    private ChunkRow mapRow(ResultSet rs, int i) throws SQLException {
        return new ChunkRow(
                (UUID) rs.getObject("chunk_id"),
                rs.getString("chunk_text"),
                (UUID) rs.getObject("document_id"),
                rs.getInt("page_number"),
                rs.getString("document_name"),
                rs.getInt("version"),
                null,
                null
        );
    }

    private ChunkRow mapRowWithHeadline(ResultSet rs, int i) throws SQLException {
        return new ChunkRow(
                (UUID) rs.getObject("chunk_id"),
                rs.getString("chunk_text"),
                (UUID) rs.getObject("document_id"),
                rs.getInt("page_number"),
                rs.getString("document_name"),
                rs.getInt("version"),
                rs.getString("headline"),
                null
        );
    }

    private ChunkRow mapRowWithScore(ResultSet rs, int i) throws SQLException {
        return new ChunkRow(
                (UUID) rs.getObject("chunk_id"),
                rs.getString("chunk_text"),
                (UUID) rs.getObject("document_id"),
                rs.getInt("page_number"),
                rs.getString("document_name"),
                rs.getInt("version"),
                null,
                rs.getDouble("score")
        );
    }

    private void appendFilters(StringBuilder sql, List<Object> params, String module, String category) {
        if (module != null && !module.isBlank()) {
            sql.append(" AND d.module = ?");
            params.add(module);
        }
        if (category != null && !category.isBlank()) {
            sql.append(" AND d.category = ?");
            params.add(category);
        }
    }

    private String firstChars(String text, int n) {
        if (text == null) return "";
        return text.length() <= n ? text : text.substring(0, n) + "...";
    }

    private String toVectorLiteral(float[] embedding) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < embedding.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(embedding[i]);
        }
        sb.append(']');
        return sb.toString();
    }

    private record ChunkRow(UUID chunkId, String chunkText, UUID documentId, int pageNumber,
                             String documentName, int version, String headline, Double rawScore) {}
}
