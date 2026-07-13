# document

Upload, storage, checksum-based dedup/versioning, and lifecycle (list/get/soft-delete) for
source PDFs. Owns the `documents` and `pages` tables.

- `api/` — `DocumentController` (`/api/v1/documents/**`), `DocumentResponse` DTO.
- `application/` — `DocumentService`: upload (checksum dedup, storage write, kicks off a
  `processing` job), pagination, soft delete.
- `domain/` — `Document`, `Page` JPA entities. `Document` carries `@SQLRestriction
  ("deleted_at IS NULL")` so every repository query transparently excludes soft-deleted rows —
  see [ADR-0003](../../../../../../../docs/adr/0003-soft-delete-with-partial-unique-index.md).
- `infrastructure/` — `DocumentRepository`, `PageRepository` (Spring Data JPA).

Does not perform OCR/chunking/embedding itself — that's `processing`, triggered by creating a
`Job` row on upload.
