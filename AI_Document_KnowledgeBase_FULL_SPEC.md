# DocuMind
## AI-Powered Enterprise Document Knowledge Base
### Full Project Specification — Single-Machine Deployment Target

**Target hardware:** 8-core CPU, 8GB RAM, single machine, no GPU.
**Design principle:** sustained, throttled operation — never spike CPU/RAM, serialize heavy work, offload the one component that would need a GPU (the LLM) to a free-tier API.

---

## 1. Project Summary

A living, continuously-updated document knowledge base. Users upload PDFs (SRS documents, policies, manuals, etc.); the system extracts text (with OCR fallback for scans), chunks and embeds the content, and makes it searchable via hybrid keyword + semantic search. An AI chat layer answers natural-language questions by retrieving relevant chunks and generating a cited answer (document name, version, page).

This is explicitly **not** a one-time PDF-to-text converter — documents accumulate over time, get versioned, and the corpus grows incrementally without full reprocessing.

### Core capabilities
- Upload PDFs; background processing never blocks the app for other users
- Duplicate detection via checksum, with version tracking
- Hybrid search (keyword + vector similarity)
- AI chat answering with citations (document, version, page)
- Collections/projects to scope search (e.g. ERP → Accounting, Loan, HR)
- Admin visibility into job queue health and storage usage

### Explicit non-goals (v1)
- Multi-node high availability (single machine — if it goes down, everything goes down; documented and accepted tradeoff)
- Real-time collaborative editing
- Non-PDF ingestion (Word/Excel/images) — phase 2 candidate
- Concurrent heavy processing — the design deliberately serializes this

---

## 2. Architecture (Single-Machine Version)

### 2.1 Why this differs from a "textbook" distributed design

An earlier iteration of this spec used OpenSearch, NATS JetStream, MinIO, and a self-hosted GPU LLM across a Kubernetes cluster. That version is retained conceptually as the **scale-up path** (see Section 9), but is not what gets built first. On 8GB RAM, running OpenSearch's JVM alone (2–4GB heap) or a local LLM (4–6GB+ for even a small quantized model) would consume the entire machine. Every substitution below exists to avoid an idle or active memory spike that the hardware can't absorb.

### 2.2 Component list (final, for this hardware)

| Layer | Choice | Rationale |
|---|---|---|
| Backend | Single Spring Boot monolith (one JVM, modular packages: document, processing, search, chat, admin) | One JVM instead of five separate services saves ~1GB+ of pure framework overhead |
| Database + vector search | PostgreSQL + `pgvector` extension | One database does both metadata and vector similarity — no second search engine JVM to run |
| Keyword search | PostgreSQL full-text search (`tsvector`/`tsquery`) | Built into the database already running — hybrid search without a second system |
| Job queue | A `jobs` table in PostgreSQL, polled by a single `@Scheduled` worker | No message broker process needed; Postgres is already up |
| OCR | Tesseract, invoked as a one-shot CLI subprocess per document (not a persistent service) | Zero idle memory footprint between jobs |
| Embeddings | Local model `all-MiniLM-L6-v2` (~80MB, CPU-only) via a small Python microservice | Good retrieval quality at a footprint the box can sustain |
| LLM chat | **Groq free tier** (OpenAI-compatible endpoint, `llama-3.3-70b-versatile` or similar), with a **local CPU fallback** documented below | Zero cost — no credit card, no rate-limit surprises for this workload's expected volume; swappable to fully local if rate limits or data-residency ever become a concern |
| File storage | Local disk folder (`storage/`), no object storage service | One disk, no erasure coding needed on single-node hardware |
| Frontend | SvelteKit, built to static files, served directly by Spring Boot | No separate always-on Node process |
| Monitoring | Application logs + a `/health` endpoint | Prometheus + Grafana alone can cost several hundred MB — not justified at this scale |
| Orchestration | Docker Compose, not Kubernetes | Kubernetes' own control plane (etcd, API server, scheduler) can cost 1–2GB RAM for orchestration this workload doesn't need |

### 2.3 Processing pipeline (sequential, single worker)

```
Upload PDF → save file to disk, insert row in `jobs` table (status = pending) → return to user immediately
                                    │
                     (background, ONE worker thread only)
                                    │
      Pick oldest pending job → OCR if needed → detect language → chunk text
                                    │
                  Call embedding service → store chunks + vectors in Postgres
                                    │
                        Update full-text search columns
                                    │
                          Mark job status = ready
                                    │
                           Pick next pending job
```

**Critical rule: exactly one job processes at a time.** This is what prevents concurrent OCR + embedding + user queries from spiking the machine simultaneously. Implemented as a single `@Scheduled` method polling the `jobs` table every 5–10 seconds — no message broker, no thread pool for this path.

### 2.4 Query path

```
User asks question → hybrid retrieval (Postgres full-text + pgvector similarity)
     → top-k relevant chunks → hosted LLM API call with retrieved context
     → answer returned with citation (document, version, page)
```

This path stays fast (1–3 seconds) because the LLM itself isn't running on local hardware — only an outbound HTTPS call.

---

## 3. Database Schema (PostgreSQL + pgvector)

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE documents (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name            TEXT NOT NULL,
    version         INT NOT NULL DEFAULT 1,
    module          TEXT,
    category        TEXT,
    upload_date     TIMESTAMPTZ NOT NULL DEFAULT now(),
    uploaded_by     TEXT,
    status          TEXT NOT NULL DEFAULT 'pending', -- pending, ocr_running, embedding, indexed, ready, failed
    language        TEXT,
    page_count      INT,
    checksum        TEXT NOT NULL,
    file_path       TEXT NOT NULL,
    UNIQUE (checksum)
);

CREATE TABLE pages (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id     UUID NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    page_number     INT NOT NULL,
    ocr_required    BOOLEAN NOT NULL DEFAULT false,
    text            TEXT
);

CREATE TABLE chunks (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    page_id         UUID NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
    chunk_order     INT NOT NULL,
    chunk_text      TEXT NOT NULL,
    embedding       VECTOR(384),   -- 384 dims for all-MiniLM-L6-v2
    start_line      INT,
    end_line        INT,
    text_search     TSVECTOR GENERATED ALWAYS AS (to_tsvector('english', chunk_text)) STORED
);

CREATE TABLE jobs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    document_id     UUID NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
    status          TEXT NOT NULL DEFAULT 'pending', -- pending, processing, completed, failed
    stage           TEXT,          -- ocr, chunk, embed, index
    started_at      TIMESTAMPTZ,
    completed_at    TIMESTAMPTZ,
    error           TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE search_history (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    app_user        TEXT,
    question        TEXT NOT NULL,
    answer          TEXT,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- Indexes
CREATE INDEX idx_chunks_embedding ON chunks USING ivfflat (embedding vector_cosine_ops) WITH (lists = 100);
CREATE INDEX idx_chunks_text_search ON chunks USING GIN (text_search);
CREATE INDEX idx_documents_module_category ON documents (module, category);
CREATE INDEX idx_jobs_status ON jobs (status) WHERE status = 'pending';
```

**Notes for the implementing agent:**
- `checksum` is unique — duplicate upload detection is a straightforward query, not custom logic.
- `ivfflat` index requires `ANALYZE` after bulk inserts to build effectively; on a small corpus a plain sequential scan is also fine — don't over-optimize before the row count justifies it.
- Cap the Postgres connection pool (HikariCP) at 5–8 connections in `application.yml` — do not use Spring's default of 10.

---

## 4. Backend Module Structure (Single Spring Boot App)

```
src/main/java/com/knowledgebase/
├── document/
│   ├── DocumentController.java      (upload, list, get, delete)
│   ├── DocumentService.java         (checksum check, storage, versioning)
│   └── DocumentRepository.java
├── processing/
│   ├── JobWorker.java               (@Scheduled, single-threaded poller — THE core sustainability mechanism)
│   ├── OcrRunner.java               (Tesseract CLI subprocess wrapper)
│   ├── ChunkingService.java
│   └── EmbeddingClient.java         (HTTP client to the Python embedding microservice)
├── search/
│   ├── SearchController.java
│   └── HybridSearchService.java     (combines pgvector similarity + tsvector full-text)
├── chat/
│   ├── ChatController.java
│   └── LlmClient.java               (HTTP client to Groq/DeepInfra, OpenAI-compatible)
├── admin/
│   └── AdminController.java         (queue status, storage usage, failed jobs)
└── config/
    ├── DataSourceConfig.java        (connection pool limits)
    └── SchedulingConfig.java        (single-thread executor for JobWorker)
```

### Key implementation constraints for the agent

1. **`JobWorker` must run on a single-thread executor**, not the default Spring task scheduler pool. Explicitly configure:
   ```java
   @Bean
   public TaskScheduler taskScheduler() {
       ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
       scheduler.setPoolSize(1); // hard constraint — do not increase
       return scheduler;
   }
   ```
2. **OCR runs as a subprocess (`ProcessBuilder`), not an in-JVM library**, so its memory is OS-managed and released immediately when the process exits — it does not accumulate inside the JVM heap.
3. **JVM heap capped explicitly**: run with `-Xmx1200m` in the Docker container, not left to JVM defaults (which can claim up to 25% of host RAM automatically).
4. **Set `spring.datasource.hikari.maximum-pool-size=6`** in `application.yml`.

---

## 5. Embedding Microservice (Python, minimal)

```
embedder/
├── main.py            (FastAPI, single POST /embed endpoint)
├── requirements.txt   (fastapi, uvicorn, sentence-transformers)
└── Dockerfile
```

- Model: `sentence-transformers/all-MiniLM-L6-v2` (384-dim, ~80MB) — loaded once at startup, kept in memory.
- Single worker process (`uvicorn --workers 1`) — do not run multiple workers, each would duplicate the loaded model in memory.
- Batches requests where possible (embed all chunks of one document in one call) rather than one HTTP round-trip per chunk.

---

## 6. Feature Specifications

### 6.1 Duplicate detection & versioning
- On upload, compute SHA-256 checksum before writing to disk.
- If checksum matches an existing `documents` row → respond with `409 Conflict` and options: replace (new version row), keep both, or cancel — decided by the frontend, not silently by the backend.
- "Replace" inserts a new `documents` row with `version = previous + 1`, same logical name — never overwrites or deletes the prior version.

### 6.2 Incremental indexing
- New uploads are the only unit of processing — the job worker never re-touches already-`ready` documents.
- No "rebuild index" operation should exist in v1; if reprocessing is ever needed, it's a manual, explicit per-document action, not automatic.

### 6.3 Hybrid search
- Combine a `pgvector` cosine-similarity query and a `tsvector` full-text query against `chunks`, merge and re-rank results (e.g. reciprocal rank fusion), return top-k with document/version/page metadata attached.
- **Each result must include a highlighted snippet, not just the raw chunk.** Use Postgres `ts_headline('english', chunk_text, plainto_tsquery('english', :query))` to generate a snippet with the matched term(s) wrapped in `<b>` tags — this is the "context" the user sees before opening the full document. For pure vector-similarity matches with no exact keyword hit, fall back to the first ~200 characters of the chunk as the snippet.
- Search response shape per result: `{ documentId, documentName, version, pageNumber, snippet, chunkId }` — `documentId` + `pageNumber` are what the frontend needs for click-to-open (see 6.7).

### 6.7 Click-to-open at exact location
- `GET /api/documents/{id}/file` streams the original PDF from `storage/` (`Content-Type: application/pdf`) so the frontend can render it without a separate file host.
- Frontend renders PDFs using **PDF.js** (open-source, the standard for in-browser PDF rendering with page-jump support).
- Clicking a search result or a chat citation opens the PDF viewer and calls PDF.js's page-navigation API with that result's `pageNumber` — landing the user directly on the page containing the match, not the start of the document.
- Optional but recommended: pass the matched term into PDF.js's text-highlight layer so it's visually highlighted on the rendered page itself, not just in the search-results snippet.

### 6.4 AI chat with citations
- Retrieve top-k chunks for the question → construct a prompt instructing the model to answer **only** from provided context and to cite document name + page for each claim → call the hosted LLM API → return answer + structured citation list (not just inline text — the frontend should be able to render clickable citations).

### 6.5 Collections
- `module`/`category` columns on `documents` double as the collection scope. Search endpoints accept an optional `module`/`category` filter; omitting it searches everything.

### 6.6 Admin visibility
- `/admin/status` endpoint returning: pending job count, currently-processing document (if any), failed job count with error messages, total documents, total storage used (`du` on the `storage/` folder or a running byte counter).

---

## 7. Advanced Search: Fuzzy Matching, Spelling Correction & Sequence Ranking

The basic hybrid search in Section 6.3 (keyword + vector) has two real gaps: it returns **zero results** on typos or misspellings, and it treats queries as an unordered bag of words — a search for `"i"` alone can match hundreds of unrelated documents (since `"i"` is a substring/stopword), while a multi-word query like `"i am developer"` gets no credit for the words appearing together in sequence. This section replaces the two-tier hybrid search with a **six-tier ranking pipeline** that always returns results ranked by closeness, never a hard cutoff to zero, and never over-matches on short/common words.

### 7.1 Schema additions

```sql
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE EXTENSION IF NOT EXISTS fuzzystrmatch;

-- Trigram index for whole-string fuzzy/typo matching
CREATE INDEX idx_chunks_trgm ON chunks USING GIN (chunk_text gin_trgm_ops);

-- 'simple' config tsvector (does NOT strip stopwords like "i", "am") — needed
-- so bigram/phrase checks can use short/common words as part of a sequence,
-- even though they're excluded from the normal 'english' keyword index.
ALTER TABLE chunks ADD COLUMN text_search_simple TSVECTOR
    GENERATED ALWAYS AS (to_tsvector('simple', chunk_text)) STORED;
CREATE INDEX idx_chunks_text_search_simple ON chunks USING GIN (text_search_simple);

-- Small vocabulary of real words seen in the corpus, used for spell correction
CREATE TABLE search_vocabulary (
    word        TEXT PRIMARY KEY,
    frequency   INT NOT NULL DEFAULT 1
);
```

`search_vocabulary` is populated/updated incrementally as part of the Phase 2 processing pipeline — after chunking a document, upsert its distinct words (lowercased, punctuation stripped) into this table, incrementing `frequency` on conflict. This keeps the vocabulary current without a separate batch job.

### 7.2 The six-tier ranking pipeline

```
Raw query: "i am develper"
   │
1. SPELL CORRECTION — for each query word not found in search_vocabulary,
   find the closest real word via Levenshtein distance (fuzzystrmatch),
   distance <= 2, breaking ties by highest frequency. Substitute silently.
   → "i am developer"
   │
2. EXACT PHRASE MATCH — phraseto_tsquery('english', corrected_query)
   against text_search. Highest-confidence tier.
   │
3. BIGRAM / SEQUENCE MATCH — break the corrected query into overlapping
   word-pairs ("i am", "am developer"), check adjacency against
   text_search_simple using to_tsquery('simple', 'word1<->word2').
   Score = (bigrams matched) / (total bigrams) — partial sequence credit,
   so "i am a senior developer" still scores 0.5 even though the exact
   3-word phrase doesn't appear.
   │
4. BAG-OF-WORDS KEYWORD MATCH — plainto_tsquery('english', corrected_query)
   against text_search, ranked with ts_rank_cd (rewards words appearing
   CLOSE TOGETHER over words scattered far apart in the same chunk).
   │
5. TRIGRAM SIMILARITY — no threshold filter, always rank by distance:
   ORDER BY chunk_text <-> corrected_query, take top-N. Catches remaining
   typo/spelling variation that step 1 didn't fully resolve.
   │
6. VECTOR / SEMANTIC SEARCH — pgvector cosine similarity on the full
   query embedding. Catches reworded phrasing with no lexical overlap.
   │
Merge all 6 tiers via reciprocal rank fusion → return top-k, ranked
closest-first. A chunk weak on one tier but strong on another still
surfaces — tiers are signals, not filters. Results are empty only if
the corpus genuinely has nothing related.
```

**Critical correction from the naive approach:** none of tiers 2–6 use a hard similarity threshold (e.g. `WHERE similarity() > 0.3`) — every tier is `ORDER BY ... LIMIT N`, always returning its top candidates regardless of how weak the match is. Thresholds are what caused the original "fuzzy search returns nothing" symptom; ranking without a cutoff is what fixes it.

### 7.3 Resource-adaptive execution (not resource-adaptive quality)

All six tiers run on every search, always — quality never degrades under load. What changes under resource pressure is **concurrency**, not which tiers execute:

```java
boolean isConstrained() {
    boolean jobActive = jobRepository.countByStatus("processing") > 0;
    double load = osBean.getSystemLoadAverage();
    return jobActive || load > (Runtime.getRuntime().availableProcessors() * 0.75);
}
```

- **Resources available** (`isConstrained() == false`): run all 6 tiers concurrently via `CompletableFuture`, on a thread pool capped at `availableProcessors - 1` (reserve one core headroom even in the fast path). Typical latency: ~50–150ms.
- **Resources constrained** (a document is actively OCR'ing/embedding, or CPU load is already high): run all 6 tiers **sequentially on the calling thread — no new threads spawned**, so search work doesn't compete with the active job for cores. Same ranked-quality result, just slower (roughly 500ms–2s depending on corpus size). The user waits; they don't get a worse answer.

This is implemented as a `ResourceMonitor` component (add to the module structure in Section 4, under `search/`), consulted once per search request to choose the execution path.

### 7.4 What this specifically fixes

| Symptom | Root cause | Fixed by |
|---|---|---|
| Fuzzy/misspelled search returns zero results | Threshold-based filtering (`WHERE similarity > X`) cuts off weak matches entirely | Tier 5 (no-threshold trigram ranking) + Tier 1 (spell correction) |
| Searching `"i"` matches almost every document | `"i"` is an English stopword (stripped by `tsvector`) and/or a substring of many words | Tier 3 uses `text_search_simple` (stopwords preserved) specifically for sequence checks, not standalone word matching — a lone `"i"` has no bigram partner and gets no artificial boost |
| `"i am developer"` doesn't rank above documents with the words scattered randomly | Bag-of-words search treats word order/proximity as irrelevant | Tiers 2–3 (phrase + bigram) explicitly reward sequence; Tier 4's `ts_rank_cd` additionally rewards proximity even in the loose bag-of-words tier |

---

## 8. API Endpoints (for the agent to implement)

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/documents` | Upload a PDF (multipart) |
| `GET` | `/api/documents` | List documents (filter by module/category/status) |
| `GET` | `/api/documents/{id}` | Get document metadata + version history |
| `DELETE` | `/api/documents/{id}` | Remove a document (and cascade chunks/pages) |
| `GET` | `/api/documents/{id}/status` | Poll processing status for one document |
| `GET` | `/api/documents/{id}/file` | Stream the original PDF (for the PDF.js viewer, supports jump-to-page) |
| `GET` | `/api/search?q=...&module=...` | Hybrid search — returns highlighted snippets + `documentId`/`pageNumber` for click-to-open |
| `POST` | `/api/chat` | `{ "question": "..." }` → answer + citations |
| `GET` | `/api/admin/status` | Queue health, storage usage, failures |
| `GET` | `/health` | Liveness/readiness check |

---

## 9. Enterprise-Grade Software Design Standards

Everything so far specifies *what* to build. This section specifies *how* to build it so the codebase holds up under real enterprise use — maintainable by more than one developer, safe to change without breaking things, and credible if it's ever audited or handed to a new team. None of this conflicts with the resource-conscious single-machine design; good architecture and low resource usage are independent concerns.

### 9.1 Layered architecture within the monolith

Even though this ships as a single Spring Boot process (Section 4), enforce strict internal layering per module — a modular monolith should be structured so it could be split into real microservices later with minimal rework:

```
document/
├── api/            → Controllers only. No business logic. Maps HTTP <-> DTOs.
├── application/    → Service layer. Orchestrates use cases, transaction boundaries live here.
├── domain/         → Core entities, value objects, domain rules. No Spring/JPA annotations
│                     bleeding in beyond what's unavoidable — this layer should be testable
│                     with zero framework dependencies.
└── infrastructure/ → Repositories, external clients (embedding service, LLM API), file I/O.
```

**Rule enforced across all modules:** controllers never call repositories directly, and domain logic never depends on Spring or JPA types. This is what keeps a "modular monolith" from silently becoming a tangled ball of mud — the most common way monoliths fail is not the deployment model, it's skipping this discipline internally.

### 9.2 API design standards

- **Versioned from day one**: `/api/v1/documents`, not `/api/documents` — free to add now, expensive to retrofit once clients depend on unversioned paths.
- **Consistent error envelope** across every endpoint, not ad-hoc per controller:
  ```json
  { "error": { "code": "DOCUMENT_DUPLICATE", "message": "...", "details": {} } }
  ```
- **Idempotency** on upload: the checksum-based duplicate detection (Section 6.1) already gives this for free — retried uploads are safe, not accidental duplicates.
- **Pagination on every list endpoint** (`/api/v1/documents`, `/api/v1/search`) — `?page=&size=`, never return an unbounded result set, even if the corpus is small today.
- **OpenAPI/Swagger spec generated from code** (springdoc-openapi) — living documentation, not a hand-maintained doc that drifts from reality.

### 9.3 Code quality gates

| Practice | Enforcement |
|---|---|
| Static analysis | SpotBugs + Checkstyle (or equivalent) run in CI; build fails on new violations |
| Test coverage | JaCoCo, minimum threshold on `domain/` and `application/` layers specifically — not a vanity number on the whole codebase, since controllers/DTOs are low-value to chase for coverage |
| Dependency scanning | OWASP Dependency-Check (or `npm audit`/similar for the frontend) run in CI — catches known-vulnerable libraries before they ship |
| Code review | No direct pushes to `main` — every change via pull request, even solo, so there's a paper trail and a forcing function to re-read your own diff |

### 9.4 Testing pyramid (distinct from the agent-run phase tests in Section 13)

Section 13's phase-by-phase tests validate *the system behaves as specified*. This is a separate, ongoing engineering practice for *the code stays correct as it changes*:

- **Unit tests** (majority of tests): domain logic, chunking algorithm, spell-correction/ranking logic in isolation — no Spring context, fast (milliseconds), run on every save.
- **Integration tests**: repository layer against a real (test) Postgres instance via Testcontainers — catches SQL/mapping bugs unit tests can't.
- **Contract tests**: the API endpoint shapes in Section 8 — verifies request/response schemas don't silently drift as the code evolves.
- **End-to-end tests**: the Playwright-based checks already specified in Phase 5/13 — fewest in number, slowest to run, reserved for full-flow validation.

### 9.5 Observability discipline (not just the metrics from Section 2)

- **Structured logging** (JSON, not plain text) from day one — `documentId`, `jobId`, and a `correlationId` propagated through every log line touching a given request, so a single upload's full lifecycle (upload → OCR → embed → index) can be traced by one ID across log files.
- **No `System.out.println` or stack-trace-only error handling** — every caught exception logs with context (what operation, what document/job ID) before either recovering or failing the job.
- **Health checks distinguish liveness from readiness**: `/health/live` (is the process up) vs `/health/ready` (is the DB reachable, is the job worker not stuck) — a subtle but real distinction Kubernetes-style orchestration (and good ops practice generally) depends on, worth having even on Docker Compose.

### 9.6 Configuration & secrets discipline

- **No secrets in source control, ever** — `.env` files git-ignored, a `.env.example` committed instead showing required keys with placeholder values.
- **Fail fast on missing required config** — the app should refuse to start (with a clear error) if `LLM_API_KEY` or `DB_PASSWORD` is unset, rather than starting and failing confusingly on first use.
- **Externalized, environment-specific config** via Spring Profiles (`application-dev.yml`, `application-prod.yml`) — no hardcoded environment assumptions in code.

### 9.7 Data integrity & migration discipline

- **Schema changes via versioned migrations** (Flyway or Liquibase), never manual `ALTER TABLE` against production — every schema change in this spec (Section 3, Section 7.1) should exist as a numbered migration file, giving a reproducible, auditable history of the database structure.
- **Soft deletes for documents**, not hard `DELETE` — an enterprise document system should default to recoverable deletion (a `deleted_at` timestamp, filtered out of normal queries) given the compliance-adjacent nature of the content (SRS documents, financial records).

### 9.8 Documentation as a deliverable, not an afterthought

- **README per module** explaining its responsibility and how to run its tests in isolation.
- **Architecture Decision Records (ADRs)** — short markdown files capturing *why* a non-obvious choice was made (e.g., "why pgvector instead of a dedicated vector DB," "why single-worker job processing") — exactly the kind of reasoning already captured in this spec's rationale columns, formalized as the codebase evolves so future decisions don't lose their context the way undocumented tribal knowledge does.

### 9.9 What NOT to over-engineer (staying honest about scale)

Enterprise practices can be taken too far for a single-machine, small-team system. Explicitly skip, for now:
- Event sourcing / CQRS — no justified complexity at this scale.
- A service mesh or API gateway — Docker Compose + a reverse proxy is sufficient until there are actually multiple independently-scaled services (Section 15's future path).
- Multi-region/multi-tenant architecture — not a stated requirement; don't design for hypothetical future customers at the cost of shipping the real one.

The goal of this section is **code that's disciplined and honest about its own boundaries**, not maximal enterprise ceremony — the same philosophy already applied to infrastructure sizing throughout this spec.

---

## 10. Docker Compose — Resource-Capped Deployment

```yaml
version: "3.9"
services:
  postgres:
    image: pgvector/pgvector:pg16
    environment:
      POSTGRES_DB: knowledgebase
      POSTGRES_USER: kb_user
      POSTGRES_PASSWORD: ${DB_PASSWORD}
    volumes:
      - pgdata:/var/lib/postgresql/data
    deploy:
      resources:
        limits:
          cpus: "2"
          memory: 1.5G
    restart: unless-stopped

  app:
    build: ./backend
    environment:
      JAVA_OPTS: "-Xmx1200m"
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/knowledgebase
      LLM_API_KEY: ${LLM_API_KEY}
      LLM_API_BASE: ${LLM_API_BASE}   # e.g. Groq or DeepInfra endpoint
    volumes:
      - ./storage:/app/storage
    depends_on:
      - postgres
      - embedder
    deploy:
      resources:
        limits:
          cpus: "3"
          memory: 1.5G
    restart: unless-stopped

  embedder:
    build: ./embedder
    deploy:
      resources:
        limits:
          cpus: "2"
          memory: 800M
    restart: unless-stopped

  frontend:
    build: ./frontend
    deploy:
      resources:
        limits:
          cpus: "0.5"
          memory: 200M
    restart: unless-stopped

volumes:
  pgdata:
```

**Total capped:** ~4GB of 8GB across containers — the remaining ~4GB is intentionally left unclaimed for OS disk cache, Tesseract's transient subprocess memory, and headroom against swap thrashing.

---

## 11. Environment Variables

**LLM provider — cost decision:**
- **Default: Groq free tier.** No credit card required. Free tier: ~30 requests/minute, ~6,000 tokens/minute, up to ~14,400 requests/day (organization-level). OpenAI-compatible endpoint — integration is a base URL + API key, no special SDK. At expected usage for this project (occasional search/chat queries, not a public multi-user app), these limits are very unlikely to be hit.
- **Documented fallback: fully local CPU inference** — zero cost forever, no rate limits, no data leaves the machine. Run a small quantized model via Ollama or llama.cpp (e.g. `Qwen2.5-1.5B-Instruct` or `Phi-3-mini`, Q4 quantization, ~1–2.3GB RAM) — small enough to coexist with the rest of the resource-capped stack, unlike the 7B+ models that required a GPU. Slower than Groq (~10–30s per answer vs. 1–3s) and somewhat lower quality, but acceptable for RAG since the model mainly synthesizes from retrieved chunks rather than reasoning from its own knowledge.
- **`LlmClient` must be written against the OpenAI-compatible chat-completions schema** so switching from Groq to a local Ollama server is a one-line config change (`LLM_API_BASE=http://localhost:11434/v1`), not a code change. Switch to the fallback if Groq rate limits are hit in real usage, free-tier terms change, or document confidentiality becomes a hard requirement.

```
DB_PASSWORD=
LLM_API_KEY=              # Groq API key (console.groq.com — free, no credit card)
LLM_API_BASE=https://api.groq.com/openai/v1   # switch to http://localhost:11434/v1 for local Ollama fallback
LLM_MODEL=llama-3.3-70b-versatile             # or a local model name (e.g. qwen2.5:1.5b) if using the fallback
EMBEDDER_URL=http://embedder:8000/embed
STORAGE_PATH=/app/storage
```

---

## 12. Non-Functional Requirements (adjusted for this hardware)

| Category | Requirement |
|---|---|
| Concurrency | Exactly one processing job runs at a time — enforced, not assumed |
| Upload responsiveness | Upload endpoint returns immediately regardless of queue depth |
| Query latency | Search/chat should stay under ~3 seconds since the LLM call is the only network-bound step |
| Memory | No single container may exceed its Docker memory limit; OS-level OOM kill is preferable to whole-machine swap thrashing |
| Durability | Nightly `pg_dump` + backup of the `storage/` folder to an external location — this machine has no replica, so backups are the only safety net |
| Failure handling | Failed jobs marked with `status = failed` and visible via `/api/admin/status`, not silently dropped |

---

## 13. Phased Build Plan — With Agent-Testable Definition of Done

Each phase below lists what to build, then a **testing scope written for an agent to verify itself** — HTTP calls, DB queries, log/metric checks, and file assertions the agent can run and check programmatically. No phase's Definition of Done depends on subjective human judgment; UI phases include a scripted browser-automation check instead of "looks right" review.

---

### Phase 1 — Foundation
**Build:** PostgreSQL schema + `pgvector` extension, Spring Boot skeleton, file upload to local disk, `jobs` table, checksum-based duplicate detection, `/health` endpoint.

**Testing scope (agent-run):**
1. `curl -X POST /api/documents -F file=@sample.pdf` → assert HTTP 201, response JSON contains `id`, `checksum`, `status: "pending"`.
2. Re-upload the same file → assert HTTP 409 with a duplicate-detection message.
3. `psql` query: `SELECT COUNT(*) FROM documents WHERE checksum = '<sha256>'` → assert exactly 1 row exists after step 1 (not 2, even after the 409 in step 2).
4. `psql` query: `SELECT status FROM jobs WHERE document_id = '<id>'` → assert a row exists with `status = 'pending'`.
5. `curl /health` → assert HTTP 200.
6. Confirm the uploaded file exists on disk at the expected `storage/` path.

---

### Phase 2 — Processing Pipeline
**Build:** Single-threaded `JobWorker`, Tesseract subprocess integration, chunking logic, embedding microservice, vector storage.

**Testing scope (agent-run):**
1. Upload a small text-based PDF. Poll `GET /api/documents/{id}/status` every 5s. Assert status transitions `pending → processing → ready` within a bounded time window (e.g., under 2 minutes for a 10-page doc) — no stuck/orphaned jobs.
2. `psql` query: `SELECT COUNT(*) FROM chunks WHERE page_id IN (SELECT id FROM pages WHERE document_id = '<id>')` → assert count > 0.
3. `psql` query: confirm every chunk row has a non-null `embedding` column and `vector_dims(embedding) = 384`.
4. Upload a scanned/image-only PDF. Assert the corresponding `pages` rows have `ocr_required = true` and non-empty `text`.
5. **Concurrency test (the core sustainability guarantee):** upload 3 documents within the same second. Poll the `jobs` table every 2 seconds during processing and assert **at no point does more than one row show `status = 'processing'`** — this is the single most important test in the whole spec; if it fails, the single-worker constraint isn't actually enforced.
6. Trigger a deliberately corrupt/unreadable PDF upload. Assert the job ends with `status = 'failed'` and a non-null `error` message, not a silent hang or crash of the worker.

---

### Phase 3 — Search
**Build:** Six-tier hybrid ranking pipeline per Section 7 — spell correction, phrase match, bigram/sequence match, keyword match, trigram fuzzy match, vector search — merged via reciprocal rank fusion, plus resource-adaptive execution (Section 7.3).

**Testing scope (agent-run):**
1. Upload a document containing a known unique term (e.g., "QuarterlyReconciliationXYZ"). `curl /api/search?q=QuarterlyReconciliationXYZ` → assert the response includes that document's `documentId`, correct `pageNumber`, and a `snippet` field containing the term (or `<b>` tags around it, if using `ts_headline`).
2. Search a term that exists only in meaning, not exact wording (paraphrase test) → assert the semantically related chunk still appears in results (validates the vector-similarity tier).
3. Search with a `module`/`category` filter → assert results are scoped only to matching documents.
4. Assert response time for a search against the current corpus stays under ~2–3 seconds when idle (log timestamp before/after the call).
5. **Fuzzy/typo test:** search a deliberately misspelled version of a term known to exist in an uploaded doc (e.g., "recieve" for "receive") → assert results are non-empty and the correct document still ranks near the top, not filtered out entirely.
6. **Stopword over-match test:** search the single letter `"i"` alone → assert the result set is NOT effectively every document in the corpus (i.e., result count/relevance is bounded, not a near-total match dump).
7. **Sequence test:** upload a document containing the exact sentence "I am a developer." Search `"i am developer"` → assert that document ranks at or near the top. Then create a second, unrelated document that happens to separately contain the words "i," "am," and "developer" scattered in unrelated sentences → assert the exact-phrase document ranks meaningfully higher than the scattered-words document.
8. **Bigram partial-match test:** search `"i am developer"` against a document containing "I am a senior developer" (one extra word breaking exact adjacency) → assert it still appears in results via the bigram tier, ranked below an exact-phrase match but above documents with no sequence relationship at all.
9. **Resource-adaptive execution test:** trigger a large document upload (so a job is actively `processing`), then issue a search concurrently → assert results are still complete and correctly ranked (same as the idle-state result set for the same query), and measurably slower than the idle-state baseline from test 4 — confirming the sequential fallback path runs rather than silently dropping tiers.

---

### Phase 4 — AI Chat
**Build:** Retrieval + Groq free-tier API integration (OpenAI-compatible), citation formatting, local-fallback config path.

**Testing scope (agent-run):**
1. `curl -X POST /api/chat -d '{"question": "..."}'` using a question whose answer exists in an uploaded document → assert response contains a non-empty `answer` and a `citations` array with at least one entry containing `documentId` + `pageNumber`.
2. Ask a question with **no relevant content in the corpus** → assert the model's answer indicates it doesn't have that information, rather than fabricating a confident answer with no supporting citation (a citations array that's empty or a hedging answer is the pass condition; a confident unsupported claim is a fail).
3. Verify the citation's `documentId`/`pageNumber` actually corresponds to a chunk that was part of the retrieved context for that query (log the retrieved chunk IDs alongside the final citation and assert they match) — this catches the model citing something it wasn't actually given.
4. Swap `LLM_API_BASE` to a local Ollama endpoint in a test environment and re-run test 1 — assert the same request/response contract holds with no code changes required, only the env var.

---

### Phase 5 — Frontend
**Build:** SvelteKit upload UI with progress/status, search UI with highlighted snippets, PDF.js viewer with page-jump, chat UI with clickable citations, admin status page.

**Testing scope (agent-run):**
1. Scripted browser automation (e.g., Playwright): load the app, upload a test PDF via the file input, assert the status indicator changes from "pending" to "ready" within the polling window.
2. Playwright: type a known term into the search box, assert at least one result renders with visible highlighted text.
3. Playwright: click a search result, assert the PDF viewer opens and the page indicator/scroll position matches the `pageNumber` returned by the API (can be asserted via the viewer's exposed current-page state, not visual inspection).
4. Playwright: submit a chat question, assert an answer renders and at least one citation is clickable and opens the correct document/page (same check as above).
5. `curl /api/admin/status` → assert the response includes pending/processing/failed job counts and total storage used, and that the admin page renders these same numbers (cross-check API response against rendered DOM text).

---

### Phase 6 — Hardening
**Build:** Docker Compose resource limits applied, log rotation, backup script, load test with a large scanned PDF.

**Testing scope (agent-run):**
1. Run `docker stats` during Phase 2's concurrency test (3 simultaneous uploads) → assert no container exceeds its configured memory limit (Section 8) at any sampled point.
2. Upload a large (100+ page) scanned PDF. Confirm the app and search endpoints remain responsive (`curl /health` and `curl /api/search?q=test` both return within a few seconds) *while* the large document is still processing in the background — this is the "upload never blocks the app" requirement, directly testable.
3. Run the backup script manually, then assert the expected `pg_dump` file and a copy of the `storage/` folder exist at the backup destination with non-zero size.
4. Kill the `app` container mid-job (`docker kill`), restart it, and assert the interrupted job is either resumed or clearly marked `failed` on restart — not left silently stuck in `processing` forever.

---

## 14. Backups (mandatory, even on one machine)

- **Nightly `pg_dump`** of the full database to an external drive or cloud storage — this is the only copy; there is no replica.
- **Nightly sync of the `storage/` folder** (original PDFs) to the same external location — irreplaceable source data.
- A simple cron job or systemd timer running a shell script is sufficient; no backup framework needed at this scale.

---

## 15. Future Scale-Up Path (not built now, but the upgrade route)

If usage grows beyond what this machine can sustain, the components below are direct, non-disruptive replacements — the schema and API contracts don't need to change, only the infrastructure behind them:

| Component now | Upgrade path later |
|---|---|
| Single Spring Boot monolith | Split into the original 5 microservices (Document/Processing/Search/Admin/Chat) |
| PostgreSQL + pgvector | Add OpenSearch alongside for distributed hybrid search at high volume |
| `jobs` table polling | Move to NATS JetStream or RabbitMQ for true async job distribution |
| Local disk storage | MinIO (S3-compatible) distributed storage |
| Hosted LLM API | Self-hosted Ollama/vLLM on a dedicated GPU node, if data residency later requires it |
| Docker Compose | Kubernetes, once multi-node orchestration is actually needed |

Nothing in this single-machine build is throwaway work — it's the same domain model and API surface, just running on more/bigger infrastructure when the time comes.

---

## 16. v1 MVP Scope — Build This First

Not every feature in this spec carries equal priority. To keep the build order unambiguous, ship in this order and treat everything past the line as explicitly deferred:

**Build first (v1 — the core loop):**
- Upload PDF → sequential processing (OCR → chunk → embed) → hybrid search → highlighted snippets → click-to-open at exact page (Sections 3–7, 6.1–6.3, 6.7)
- AI chat with citations (Section 6.4)
- Basic job status visibility (`/api/documents/{id}/status`)

**Defer until the core loop is proven and in real use:**
- Collections/scoped search (Section 6.5) — add once there's more than one real document category to separate
- Admin dashboard analytics beyond basic queue status (Section 6.6) — a simple `/api/admin/status` endpoint is enough at first; a full UI dashboard is not
- Version comparison / "requirement changed across versions" queries (Section 6.2's comparison behavior) — versioning itself (checksum + version number) ships in v1, but cross-version diff/compare is a v2 feature
- Role-based access control — flag this as a known gap for v1 rather than skipping silently; revisit before this holds any genuinely sensitive documents

Do not build deferred items in parallel with the core loop — the core loop is what validates whether the chunking strategy, embedding model, and hybrid search actually produce useful answers on real documents. Everything else is easier to get right once that's confirmed.

---

## 17. v2 Feature Additions: Multi-Format Support, Document Management & UI Overhaul

This section specifies the next round of features, layered on top of the completed v1 build (Phases 1–6, Section 9 hardening). Each subsection includes the schema/backend/frontend changes needed and closes with an agent-testable Phase 7 definition of done, consistent with the rest of this spec.

### 17.1 Multi-format document support (DOCX, XLSX)

**Schema change:**
```sql
ALTER TABLE documents ADD COLUMN file_type TEXT NOT NULL DEFAULT 'pdf'; -- 'pdf' | 'docx' | 'xlsx'
```

**Extraction, per type (no OCR needed for either — both are native text/structured formats):**
- **DOCX**: Apache POI (`XWPFDocument`) extracts paragraphs directly. Chunk by paragraph groups, same as PDF page-based chunking conceptually, but the "page" concept doesn't exist natively in a docx — track a **section/paragraph index** instead and store it in `pages.page_number` as a synthetic sequential value, with a `location_label` column added for human-readable display (e.g. "Section 3").
- **XLSX**: Apache POI (`XSSFWorkbook`) extracts cell data per sheet. Chunk per sheet, in row ranges (e.g. 40 rows per chunk) rather than by page. Store `location_label` as e.g. `"Sheet: Revenue, Rows 10–50"`.

```sql
ALTER TABLE pages ADD COLUMN location_label TEXT; -- human-readable position, format varies by file_type
```

- The processing pipeline (Section 2.3) gains a routing step: `file_type` determines which extractor runs (PDFBox+Tesseract / POI-docx / POI-xlsx) before the shared chunk → embed → index steps, which are format-agnostic from that point on.
- **Viewer honesty**: PDF.js only renders PDFs. Rather than adding heavyweight docx/xlsx-to-PDF conversion (LibreOffice headless would work but is a real resource cost on an 8GB box), v2 scope is: **docx/xlsx are fully searchable and chat-answerable, but citations for these formats open as a download rather than an inline page-jump viewer** — search/chat results still show `location_label` for context, they just don't get the PDF.js jump-to-page experience PDFs get. This is a deliberate, documented scope line, not an oversight.

### 17.2 Download option on citation/file view

- New endpoint: `GET /api/v1/documents/{id}/download` — same file stream as the existing `/file` endpoint, but with `Content-Disposition: attachment; filename="..."` instead of `inline`, forcing a save-as rather than in-browser render.
- The PDF viewer modal (opened from a search result or chat citation) gets a persistent **Download** button in its header, alongside the existing page-jump view — calls the new endpoint directly.
- For docx/xlsx citations (Section 17.1), the citation click *is* the download action directly, since there's no inline viewer for those types in v2.

### 17.3 "Manage Documents" page

- New button in the top bar (next to the existing stat badges) labeled **Manage Documents**, opening a dedicated full-page route (`/documents` in SvelteKit) — not a modal, since this needs real screen space for a full list/table.
- Backend: extend `GET /api/v1/documents` to accept `?q=&type=&status=&module=&page=&size=&sort=` — the same endpoint the sidebar already uses, now with richer filtering for this page specifically.
- Page contents: a searchable, filterable, paginated table — columns for name, version, type, status, upload date, size — with row actions: **view** (opens viewer/download per 17.2), **download**, **delete** (soft delete, per the existing recoverable-delete design), **reprocess** (for documents in `failed` status).
- This page is where the "many documents" problem gets a real management surface, distinct from the lightweight sidebar (17.4) which is intentionally minimal.

### 17.4 Sidebar: last 5–10 documents only, opens in new tab

- The left sidebar's Documents list changes from "all documents" to **the 10 most recently uploaded**, ordered by `upload_date DESC` — a simple `LIMIT 10` on the existing query, no new endpoint needed.
- Add a **"View all →"** link at the bottom of the sidebar list, linking to the Manage Documents page (17.3).
- Clicking a document in the sidebar opens it in a **new browser tab** (`target="_blank"` on a link to `/documents/{id}`, a dedicated single-document view page showing the PDF.js viewer or download prompt), rather than replacing the current view — so searching/chatting isn't interrupted by a document click.

### 17.5 Grouped, resolution-friendly search results UI

**The problem:** with many documents in the corpus, a flat list of chunk-level results (the current UI, visible in the screenshot) becomes a long undifferentiated scroll once multiple documents each contribute several hits — hard to scan by document.

**The fix — two-level results, master/detail layout:**
```
┌─────────────────────────────┬───────────────────────────────────┐
│ Matching documents (left)   │ Hits within selected document      │
│                              │ (right)                            │
│ ○ CR_HOFIN_2024_[BEFHO-]...  │ p.39  adjustment payable voucher   │
│    6 hits                   │   on difference payable amount...  │
│ ○ CR_HOFIN-2024_FINHOV2-391  │                                     │
│    2 hits                   │ p.46  Adjustment Payable Voucher   │
│ ○ CR_HOFIN_2024_[FINHOV2...  │   Project Account code Debit...    │
│    1 hit                    │                                     │
└─────────────────────────────┴───────────────────────────────────┘
```
- Left pane: one row per **document**, not per chunk — document name, total hit count, and the single highest-relevance snippet as a preview. Clicking a row selects it (highlighted state).
- Right pane: all hits for the **selected** document, each with page number/location label, highlighted snippet, and click-to-open (existing behavior from Section 6.7/17.2).
- **Backend change**: add `GET /api/v1/search/grouped?q=...` returning results pre-grouped by document (`[{ documentId, documentName, hitCount, topSnippet, hits: [...] }]`) rather than a flat array — grouping server-side keeps pagination/ranking consistent rather than re-grouping an already-paginated flat list client-side, which would break at the page boundary.
- **Responsive behavior** (the "resolution friendly" requirement): on narrow viewports (below a defined breakpoint, e.g. 768px), the two panes stack vertically instead of side-by-side — document list on top (collapsible), hits below, selecting a document scrolls the hits into view rather than requiring two visible columns. Use CSS Grid with `grid-template-columns` switching between `1fr` (stacked) and a fixed-left/flexible-right split via a media query, not a JS-computed layout — keeps it robust without added complexity.

### 17.6 Apple-inspired motion and micro-interactions

"Inspired by," not a literal clone — the goal is restraint and physical plausibility, not decoration. Concretely:

- **Easing**: use `cubic-bezier(0.4, 0.0, 0.2, 1)` ("ease-out" style) for anything appearing/expanding, and its reverse for anything collapsing/dismissing — avoid linear or default browser easing, which reads as mechanical rather than physical.
- **Duration discipline**: 150–250ms for small UI state changes (hover, selection, panel toggle), 300–400ms for larger transitions (page/panel swaps). Nothing longer — Apple's motion language is fast and subtle, not slow and showy.
- **Implementation**: use **Svelte's built-in transition/animate directives** (`fade`, `fly`, `scale`, `flip`) with the custom easing above — deliberately not a heavier animation library (Framer Motion-equivalents), consistent with this project's resource-conscious philosophy. Svelte's transitions compile to plain CSS/JS with no runtime library cost.
- **Concrete places to apply it**:
  - Search results and document rows: subtle `fade` + slight `fly` (8px upward) on appearance, staggered a few ms apart when a new result set loads.
  - Hover states on document rows/buttons: scale to `1.01–1.02` with a soft shadow lift, not a color-only change.
  - The Manage Documents page and single-document view (new tab): fade-in on load rather than an abrupt paint.
  - Status badge changes (pending → processing → ready): animate the badge's background color transition rather than an instant swap, so state changes feel noticed rather than jarring.
  - Loading states: prefer a subtle skeleton shimmer over a spinner where a layout is already known (e.g. the search results panel while a query is in flight) — feels calmer and closer to native macOS/iOS loading patterns than a spinning indicator.
- **What to avoid**: bounce/elastic easing (reads as playful/toy-like, not Apple's register), parallax or 3D-tilt effects (unnecessary complexity for a document tool), animating more than one property change per interaction where a single one would read clearly.

---

### Phase 7 — v2 Feature Additions
**Build:** Sections 17.1–17.6 above.

**Testing scope (agent-run):**
1. Upload a `.docx` and a `.xlsx` file → assert both reach `status: ready`, `file_type` is stored correctly, and `GET /api/v1/search?q=...` returns hits from both with a populated `location_label`.
2. `curl /api/v1/documents/{id}/download` for a PDF → assert `Content-Disposition: attachment` header (distinct from `/file`'s `inline`).
3. Load `/documents` (Manage Documents page) → assert it renders a paginated table independent of the sidebar, and that filtering by `type=xlsx` returns only spreadsheet documents.
4. Assert the sidebar's document list never renders more than 10 items regardless of total corpus size, and that clicking one opens `/documents/{id}` in a new tab (not a navigation of the current page).
5. `curl /api/v1/search/grouped?q=...` against a corpus with hits spread across 3+ documents → assert the response is grouped by `documentId` with a correct `hitCount` per group, not a flat array.
6. Playwright: at a narrow viewport width (e.g. 375px), assert the search results layout stacks vertically (single column); at a wide viewport (e.g. 1440px), assert it renders as two side-by-side panes — same underlying data, layout only.
7. Playwright: assert transition durations on a sampled UI interaction (e.g. search result appearance) fall within the 150–400ms range specified in 17.6, and that no `bounce`/elastic easing curve is present in the compiled CSS.

---

## 18. Summary for the Implementing Agent

Build in this order: **schema → upload/storage → single-threaded job worker → OCR → embedding → hybrid search → chat → frontend → hardening → v2 features (Section 17).** Do not advance to the next phase until the current phase's testing scope (Section 11) passes — each phase's tests are written to be run by an agent directly (curl calls, DB queries, Docker stats, scripted browser checks), so there's no ambiguity about "done."

The one rule that overrides all others: **never let more than one processing job run concurrently, and never let any container exceed its assigned memory limit.** Phase 2's concurrency test and Phase 6's `docker stats` check exist specifically to catch a violation of this rule — treat a failure of either as a blocking bug, not a minor issue, regardless of what else is working.
