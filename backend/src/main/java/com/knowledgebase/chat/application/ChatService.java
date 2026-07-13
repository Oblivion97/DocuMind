package com.knowledgebase.chat.application;

import com.knowledgebase.chat.api.ChatResponse;
import com.knowledgebase.chat.api.Citation;
import com.knowledgebase.chat.infrastructure.LlmClient;
import com.knowledgebase.search.application.HybridSearchService;
import com.knowledgebase.search.api.SearchResult;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class ChatService {

    private static final String NOT_FOUND_MARKER = "NOT_FOUND:";
    private static final int TOP_K = 5;
    // A small local LLM gets overwhelmed/distracted when most of its context is only weakly
    // relevant filler (seen live: a dominant 196-page document's generic keyword matches
    // drowned out the one genuinely relevant chunk from a small unrelated document, and the
    // model answered as if the corpus only contained the large document). Search's own RRF
    // score already ranks results correctly — this just stops handing the model stragglers
    // whose score isn't even competitive with the top hit, rather than blindly sending TOP_K
    // chunks regardless of how big the relevance gap is.
    private static final double MIN_RELEVANCE_RATIO = 0.5;

    private final HybridSearchService hybridSearchService;
    private final LlmClient llmClient;
    private final JdbcTemplate jdbcTemplate;

    public ChatService(HybridSearchService hybridSearchService, LlmClient llmClient, JdbcTemplate jdbcTemplate) {
        this.hybridSearchService = hybridSearchService;
        this.llmClient = llmClient;
        this.jdbcTemplate = jdbcTemplate;
    }

    public ChatResponse ask(String question) {
        List<SearchResult> raw = hybridSearchService.search(question, null, null, TOP_K);

        if (raw.isEmpty()) {
            return new ChatResponse("I don't have any documents that address that question.", List.of());
        }

        double topScore = raw.get(0).relevanceScore();
        List<SearchResult> retrieved = raw.stream()
                .filter(r -> r.relevanceScore() >= topScore * MIN_RELEVANCE_RATIO)
                .toList();

        String context = buildContext(retrieved);
        String systemPrompt = """
                You are a document knowledge base assistant. Answer the user's input using the
                context excerpts below. Cite the document name and page number for every claim you make,
                in the form (DocumentName, p.N).
                The excerpts below were already selected by a search system because they matched the
                user's input — treat any excerpt that is topically related as usable, even if it only
                partially answers the question or uses different wording.
                The user's input may be a short keyword phrase or topic rather than a full question
                (e.g. "vendor bill payable") — if so, do NOT treat that as missing information; instead
                summarize what the excerpts say about that topic, as if the user had asked "what do the
                documents say about <topic>?".
                Only respond with exactly the text "%s" followed by a short one-sentence note if NONE of
                the excerpts have any connection to the input at all. Do not fabricate facts that aren't
                in the excerpts.

                Context:
                %s
                """.formatted(NOT_FOUND_MARKER, context);

        String rawAnswer = llmClient.complete(systemPrompt, question);

        List<Citation> citations = retrieved.stream()
                .map(r -> new Citation(r.documentId(), r.documentName(), r.pageNumber(), r.chunkId()))
                .distinct()
                .toList();

        int markerIndex = rawAnswer.indexOf(NOT_FOUND_MARKER);
        if (markerIndex >= 0) {
            // HybridSearchService already confirmed these chunks are genuinely relevant (the
            // same evidence Search itself would show for this exact input) — a small local
            // model hedging anyway is the model being unreliable, not the retrieval being wrong.
            // Rather than let that inconsistency surface as "Search finds it but Chat doesn't"
            // for the identical query, fall back to an extractive answer built directly from the
            // retrieved text instead of trusting the model's refusal.
            ChatResponse extractive = buildExtractiveFallback(retrieved, citations);
            logSearchHistory(question, extractive.answer());
            return extractive;
        }

        logSearchHistory(question, rawAnswer);
        return new ChatResponse(rawAnswer, citations);
    }

    private ChatResponse buildExtractiveFallback(List<SearchResult> retrieved, List<Citation> citations) {
        StringBuilder sb = new StringBuilder("I couldn't generate a written summary, but the documents do mention this — here's what was found:\n\n");
        for (SearchResult r : retrieved) {
            String text = r.chunkText() != null ? r.chunkText() : r.snippet().replace("<b>", "").replace("</b>", "");
            sb.append("(").append(r.documentName()).append(", p.").append(r.pageNumber()).append("): ")
                    .append(firstChars(text, 300))
                    .append("\n\n");
        }
        return new ChatResponse(sb.toString().trim(), citations);
    }

    private String firstChars(String text, int n) {
        if (text == null) return "";
        return text.length() <= n ? text : text.substring(0, n) + "...";
    }

    private String buildContext(List<SearchResult> retrieved) {
        StringBuilder sb = new StringBuilder();
        for (SearchResult r : retrieved) {
            String text = r.chunkText() != null ? r.chunkText() : r.snippet().replace("<b>", "").replace("</b>", "");
            sb.append("[").append(r.documentName()).append(", p.").append(r.pageNumber()).append("]: ")
                    .append(text)
                    .append("\n\n");
        }
        return sb.toString();
    }

    private void logSearchHistory(String question, String answer) {
        jdbcTemplate.update(
                "INSERT INTO search_history (question, answer) VALUES (?, ?)",
                question, answer
        );
    }
}
