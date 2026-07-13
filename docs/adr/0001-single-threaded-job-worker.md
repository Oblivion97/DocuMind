# ADR-0001: Single-threaded job worker as the core sustainability mechanism

## Status
Accepted (Phase 2)

## Context
Document processing (OCR, chunking, embedding) is CPU/memory-heavy and runs on hardware with
limited headroom. Running multiple documents through the pipeline concurrently risks OOM kills
and unpredictable latency under load, and there's no infrastructure budget in v1 for a real job
queue (Kafka/SQS/etc.).

## Decision
`JobWorker` polls for at most one `pending` job per tick (`@Scheduled(fixedDelay=5000)`) on a
`TaskScheduler` explicitly configured with pool size 1 (`SchedulingConfig`). Exactly one document
is ever mid-pipeline at a time; the next job doesn't start until the current one fully completes
(`completed` or `failed`).

## Consequences
- Predictable, bounded resource usage regardless of upload burst size — verified under load
  (Phase 6: 110-page and 450-page documents processed without destabilizing `/health` or
  `/api/v1/search` latency).
- Upload throughput is capped by single-job processing time; a large backlog queues up rather
  than processing in parallel. Acceptable for the current scale target; revisit if throughput
  becomes the bottleneck rather than resource ceilings.
- A container restart mid-job leaves that job's row stuck at `status='processing'` unless
  recovered — addressed by `JobWorker.recoverOrphanedJobs()` (`@PostConstruct`), verified via a
  real `docker kill` mid-job test (Phase 6).
