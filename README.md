# DocuMind

**AI-powered enterprise document knowledge base** — upload PDFs, search them with hybrid keyword + semantic search, and ask natural-language questions answered with citations (document, version, page).

Designed for a single-machine deployment (8-core CPU, 8GB RAM, no GPU): sustained, throttled operation instead of a distributed stack, with the one component that would need a GPU (the LLM) offloaded to a free-tier OpenAI-compatible API.

## Features

- **Upload & process PDFs** — background job worker extracts text (with Tesseract OCR fallback for scans), chunks, and embeds content without blocking the app
- **Duplicate detection & versioning** — checksum-based, with replace/keep-both/cancel handling
- **Hybrid search** — six-tier pipeline (spell correction, exact phrase, bigram/sequence, bag-of-words, trigram similarity, vector similarity) merged via reciprocal rank fusion
- **AI chat with citations** — retrieves relevant chunks and answers via an LLM, citing document, version, and page
- **Collections/modules** — scope search to a category (e.g. ERP → Accounting, Loan, HR)
- **Admin visibility** — job queue health, failed-job details, storage usage
- **Click-to-open** — jump straight to the cited page in an in-browser PDF viewer

## Architecture

| Layer | Choice |
|---|---|
| Backend | Spring Boot monolith (Java), layered `api/application/domain/infrastructure` per module |
| Database + vector search | PostgreSQL + `pgvector` |
| Keyword search | PostgreSQL full-text search (`tsvector`/`tsquery`, `pg_trgm`, `fuzzystrmatch`) |
| Job queue | `jobs` table polled by a single `@Scheduled` worker (strictly one job at a time) |
| OCR | Tesseract, invoked as a one-shot CLI subprocess |
| Embeddings | Local `all-MiniLM-L6-v2` model via a small FastAPI microservice |
| LLM chat | Any OpenAI-compatible endpoint (Groq free tier, Ollama, etc.) |
| File storage | Local disk (`storage/`) |
| Frontend | SvelteKit, built to static files and served by Spring Boot |
| Orchestration | Docker Compose |

See [`AI_Document_KnowledgeBase_FULL_SPEC.md`](AI_Document_KnowledgeBase_FULL_SPEC.md) for the full design spec and [`docs/adr`](docs/adr) for architecture decision records.

## Project layout

```
backend/     Spring Boot application (document, processing, search, chat, admin modules)
frontend/    SvelteKit UI
embedder/    FastAPI embedding microservice (all-MiniLM-L6-v2)
db/          Schema and migrations
docs/adr/    Architecture decision records
scripts/     Operational scripts (backups, etc.)
```

## Getting started

### Prerequisites

- Docker & Docker Compose
- (For local dev outside Docker) Java 21+, Maven, Node.js, Python 3.12+

### Run with Docker Compose

```bash
cp .env.example .env
# edit .env — set LLM_API_KEY / LLM_API_BASE / LLM_MODEL for your LLM provider

docker compose up --build
```

The app will be available at `http://localhost:8080`.

### Environment variables

| Variable | Purpose |
|---|---|
| `DB_PASSWORD` | PostgreSQL password |
| `LLM_API_KEY` | API key for the OpenAI-compatible LLM endpoint |
| `LLM_API_BASE` | Base URL of the LLM endpoint |
| `LLM_MODEL` | Model name to use for chat |
| `EMBEDDER_URL` | URL of the embedding microservice |
| `STORAGE_PATH` | Path where uploaded files are stored |

### Local development

```bash
# Backend
cd backend && ./mvnw spring-boot:run

# Frontend
cd frontend && npm install && npm run dev

# Embedder
cd embedder && pip install -r requirements.txt && uvicorn main:app --reload
```

## Testing

```bash
# Backend (unit + Testcontainers integration tests)
cd backend && ./mvnw test

# Frontend (Playwright end-to-end)
cd frontend && npm run test
```

## Backups

Nightly backups (`pg_dump` + `storage/` sync) are handled by a scheduled script — see [`scripts`](scripts). Backups are written to `backups/` locally, which is not tracked in version control.

## License

No license specified.
