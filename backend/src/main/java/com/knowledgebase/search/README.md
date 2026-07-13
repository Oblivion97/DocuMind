# search

The six-tier hybrid search pipeline — see
[ADR-0002](../../../../../../../docs/adr/0002-six-tier-hybrid-search.md) for the full rationale.

- `api/` — `SearchController` (`/api/v1/search`), `SearchResult` DTO.
- `application/` — `HybridSearchService`: spell correction, exact phrase, bigram sequence,
  bag-of-words, trigram similarity, vector search, merged via reciprocal rank fusion.
- `infrastructure/` — `ResourceMonitor` (drives the concurrent-vs-sequential tier execution
  decision based on active job / system load).

Consumed directly by `SearchController` and indirectly by `chat` (`ChatService` calls
`HybridSearchService` to retrieve context chunks before prompting the LLM).
