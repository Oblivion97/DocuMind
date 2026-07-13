# admin

Thin operational status endpoint — `AdminController` (`/api/v1/admin/status`) reports job/queue
health for manual debugging (used throughout Phase 6 hardening to catch issues like a stuck
orphaned job or a null-byte OCR insert failure). Only an `api/` layer: no dedicated service or
entity, it reads directly from existing repositories in `document`/`processing`.
