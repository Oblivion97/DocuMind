# processing

Background document pipeline: OCR fallback, chunking, embedding, vocabulary indexing. No `api/`
layer — this module has no controller, it's driven entirely by `JobWorker`'s scheduled poll.

- `application/` — `JobWorker` (single-threaded poll loop, see
  [ADR-0001](../../../../../../../docs/adr/0001-single-threaded-job-worker.md); also owns
  startup orphaned-job recovery), `ChunkingService` (paragraph-aware chunking, pure logic — see
  its unit tests), `VocabularyService` (incrementally upserts distinct words into
  `search_vocabulary` for `search`'s spell-correction tier).
- `domain/` — `Job` JPA entity (`pending`/`processing`/`completed`/`failed`, plus `stage`
  tracking `ocr`/`chunk`/`embed`/`index`).
- `infrastructure/` — `JobRepository`, `EmbeddingClient` (HTTP client to the `embedder`
  microservice), `OcrRunner` (Tesseract subprocess wrapper).

Depends on `document` (reads/writes `Document`/`Page` via their repositories) and feeds `search`
indirectly (writes chunks + vocabulary that `HybridSearchService` reads).
