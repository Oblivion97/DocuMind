# ADR-0004: `api/application/domain/infrastructure` layering per module

## Status
Accepted (Section 9.1 hardening)

## Context
The codebase started as a flat `document/`, `chat/`, `search/`, `processing/`, `admin/` package
structure with controller→service→repository call order but no explicit boundary between HTTP
concerns, business logic, persistence, and domain entities. That's fine at small scale but makes
it easy to leak infrastructure types (JPA repositories, HTTP clients) into places that shouldn't
depend on them directly, and harder to test business logic without a full Spring context.

## Decision
Each module got `api/` (controllers + request/response DTOs), `application/` (services,
orchestration), `domain/` (JPA entities), `infrastructure/` (Spring Data repositories, external
HTTP clients) sub-packages — but only where a module actually has that concern: `processing` has
no `api/` (background worker only, no controller), `admin` has only `api/` (thin status endpoint,
no dedicated service/entity). `common/` (cross-cutting `ApiException`/`GlobalExceptionHandler`)
and `config/` stayed at the top level since they aren't domain modules.

## Consequences
- Verified via `mvn compile` (clean) and a full live upload→OCR→embed→search round-trip against
  the redeployed Docker stack post-refactor — confirms the move didn't silently break wiring
  between layers.
- Cross-module dependencies now go through a package's public surface
  (`document.infrastructure.DocumentRepository`, not an implicit same-package reference), making
  the module boundary an explicit import instead of accidental proximity.
- This is layering by convention, not enforced by build tooling (e.g. no ArchUnit rule yet
  forbidding `domain` from importing `infrastructure`) — worth adding if the boundary needs to
  be defended against drift as the team grows.
