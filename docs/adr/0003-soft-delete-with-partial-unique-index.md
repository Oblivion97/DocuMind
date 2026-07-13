# ADR-0003: Soft deletes via `deleted_at` + partial unique index, not hard delete

## Status
Accepted (Section 9.7 hardening)

## Context
Enterprise document stores are compliance-adjacent — an accidental or malicious delete shouldn't
be unrecoverable, and audit trails benefit from knowing a document existed even after removal.
But the existing checksum-based dedup relied on a table-level `UNIQUE(checksum)` constraint,
which would permanently block re-uploading a checksum once its document was "deleted" — a
correctness trap for a naive soft-delete implementation.

## Decision
Added `documents.deleted_at TIMESTAMPTZ`. `DocumentService.delete()` sets it instead of removing
the row (the file on disk is deliberately kept too — recoverable deletion). `@SQLRestriction
("deleted_at IS NULL")` on the `Document` entity makes every normal repository query transparently
exclude soft-deleted rows with zero query-site changes. The table-level unique constraint on
`checksum` was replaced with a **partial** unique index,
`idx_documents_checksum_active ON documents(checksum) WHERE deleted_at IS NULL`, so a checksum
becomes reusable again once its owning document is soft-deleted.

## Consequences
- Verified live: upload → delete (`204`) → `GET` (`404`, `@SQLRestriction` working) → re-upload
  same file → `201` with a new id (partial-index fix confirmed; a naive constraint would have
  been a `500` here).
- No restore/undelete endpoint or admin "list including deleted" view exists yet — acceptable
  for now since the spec only requires soft-delete-by-default, but a real gap if recovery UX is
  ever needed.
