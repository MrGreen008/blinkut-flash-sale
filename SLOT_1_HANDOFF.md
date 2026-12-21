# Slot 1 handoff

Start with [the original brief](docs/requirements.md), [wire assumptions](README.md), [transaction walkthrough and schemas](ARCHITECTURE.md), [evidence](docs/traceability.md) and [AI log](docs/ai-usage.md).

- Workspace changes are local. Nothing committed, pushed or deployed. Docker Desktop was started for tests. An isolated Java 17 Compose run completed a real gateway purchase and was torn down.
- Final `mvn clean verify` passed 17 tests with zero skips, failures or errors. Rerun with Docker. On this Windows host Maven 3.9.11 is cached under `~/.m2/wrapper/dists` and was absent from PATH. The host JDK is 21 with compiler release 17. The Dockerfile uses Java 17. Never put generated secrets in Git.
- Walk through Inventory.reserve → Inventory.transition → Orders.create → SagaJob → Charges → WebhookJob → WebhookController → Orders.payment → inventory confirmation or compensation. Check the outbox at every business transaction.
- Preserve the hot-row predicate, database-time TTL after locking, unique reservation and buyer/key constraints, and payment cancellation tombstone. Polling leases allow retries across crashes. The catalog is empty until projection work happens.
- Before any deployment, verify the assumed callback JSON and users count, repository visibility and creation date, required evaluator secret and isolated setup flag. No external evaluator has run.
- **Stop here for Slot 1.** Future work only when requested includes publishing versioned outboxes to Redpanda, idempotent projections and notifications, cache invalidation, admission control, k6 evidence and observability with read-only AI ops. No bonus work.
