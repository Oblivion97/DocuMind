# ADR-0002: Six-tier hybrid search merged via reciprocal rank fusion

## Status
Accepted (Phase 3)

## Context
No single ranking method covers the full range of real queries: keyword search misses typos and
paraphrases, vector search misses exact terminology and short/rare-word queries, and neither
alone handles adjacency ("i am developer" vs "i developer am") or graceful degradation for a
single ambiguous word.

## Decision
`HybridSearchService` runs six tiers — spell correction (preprocessing), exact phrase, bigram
sequence, bag-of-words (`ts_rank_cd`), trigram similarity, vector/semantic — and merges the
overlapping five ranked tiers via reciprocal rank fusion (`1/(k+rank)`, k=60). No tier applies a
hard similarity cutoff to zero; a weak match on one tier can still surface via another.
`ResourceMonitor.isConstrained()` switches tier execution between concurrent
(`CompletableFuture` pool) and fully sequential depending on whether a job is actively processing
or system load is high, trading latency for resource headroom under contention.

## Consequences
- Verified live: exact-phrase/partial-sequence/scattered-terms all rank in the expected order;
  misspelled queries correctly resolve via tier-1 spell correction; single-stopword queries
  (`"i"`) don't over-match because the bigram tier requires ≥2 words.
- Query latency is the sum/max of five DB round-trips instead of one — acceptable at current
  corpus size (10-100ms observed); would need revisiting (e.g. tier result caching) at much
  larger scale.
- Adds real schema surface (`pg_trgm`, `fuzzystrmatch`, `text_search_simple`, `search_vocabulary`)
  that has to be kept in sync via `VocabularyService` as documents are processed.
