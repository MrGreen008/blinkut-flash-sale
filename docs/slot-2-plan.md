# Slot 2 checkpoints

Baseline: 17 tests passed independently, 0 failures/errors/skips. Slot 1 commit f17e35b pushed on dev and the feature branch.

| Checkpoint | Acceptance gate |
| --- | --- |
| Outbox | Real Redpanda publication, committed-only rows, strict version order, outage recovery |
| Catalog | Transactional deduplication and version checks, replay and independent reads |
| Redis | Cache-aside, bounded staleness and failure fallback |
| Admission | Distributed rate limits, bounded FIFO queue, 429 and concurrency correctness |
| Notifications | Durable deduplication, restart |
| Observability | Correlation, actual counters, scrape and log collection |
| MCP | Protocol discovery and tools against real telemetry |
| Deployment and tests | Compose smoke, load scripts, full regression, evidence and handoff |

Commit and push each verified checkpoint to the feature branch. Merge into dev only with explicit approval.
