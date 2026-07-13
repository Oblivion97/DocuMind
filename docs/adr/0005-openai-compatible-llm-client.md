# ADR-0005: OpenAI-compatible chat-completions contract for the LLM backend

## Status
Accepted (Phase 4)

## Context
The spec doesn't mandate a specific LLM provider, and tying `ChatService` to a proprietary SDK
would make swapping providers (cost, availability, self-hosting) a code change instead of a
config change.

## Decision
`LlmClient` speaks the OpenAI-compatible `/chat/completions` contract via a plain `RestTemplate`
call, configured entirely through `LlmProperties` (`documind.llm.api-base`, `api-key`, `model`).
Any backend implementing that contract works with zero code changes.

## Consequences
- Verified live: went from an unset/Groq-shaped config straight to a local Ollama server
  (`http://localhost:11434/v1`) with only environment variable changes — no code edits.
- The backend/model choice can't leak provider-specific features (e.g. native tool-calling
  schemas that don't map 1:1) without breaking portability; the citation-safety design
  (backend decides `NOT_FOUND` from a marker string, never trusts the LLM to self-report which
  chunks it used) is itself a deliberate hedge against provider/model-quality variance — a small
  local model (`qwen2.5:1.5b`) sometimes hedges more than a larger hosted model would, but the
  contract stays correct either way (see Phase 4 notes: `ChatService.ask()`'s `NOT_FOUND` marker
  is searched anywhere in the string via `indexOf`, not `startsWith`, after a real bug where a
  small model's preamble pushed the marker off position 0).
