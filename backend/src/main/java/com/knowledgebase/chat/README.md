# chat

AI chat with citations — retrieval-augmented answers grounded in `search`'s results, never in
raw LLM output. See
[ADR-0005](../../../../../../../docs/adr/0005-openai-compatible-llm-client.md) for the LLM
backend contract.

- `api/` — `ChatController` (`/api/v1/chat`), `ChatRequest`/`ChatResponse`/`Citation` DTOs.
- `application/` — `ChatService`: retrieves top-K chunks via `search.application
  .HybridSearchService`, builds a context-only prompt, decides `NOT_FOUND` purely from a marker
  string in the raw model output (never trusts the model to self-report which chunks it used) —
  citations are always built directly from the retrieved chunks, by construction, so a citation
  can never reference something the model wasn't actually given.
- `infrastructure/` — `LlmClient`: OpenAI-compatible `/chat/completions` HTTP client.

Depends on `search` for retrieval; has no persistence of its own beyond a `search_history` log
table written directly via `JdbcTemplate`.
