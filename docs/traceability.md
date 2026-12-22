# Requirements traceability

Scope is the [supplied brief](requirements.md) through Slot 3. PASS means locally demonstrated. PARTIAL means some pieces or deployment verification remain. FAIL means absent or undemonstrated. These engineering assessments do not estimate competition scores. See [local evidence](local-validation.md). The public VM is pending, so no status below constitutes live verification.

| Requirement | Status | Evidence and limits |
| --- | --- | --- |
| M1 services, contracts, auth | PASS | Five runnable Java services, service databases, Flyway, JWT and internal authentication, public gateway OpenAPI links, documented event envelopes, HMAC. Evaluator setup remains opt-in. |
| M2 inventory | PASS | Inventory and InventoryHttpTest. PostgreSQL conditional deduction, terminal row locks, TTL, constraints and rollback. 100 requests on 32 threads for 17 units gave 17 unique successful reservations, 83 HTTP 409 responses, zero remaining and zero oversold. No claim about the external hammer test. |
| M3 saga | PASS | Orders, SagaJob, Charges, WebhookJob, WebhookSignatureTest, SagaJobTest and SagaHttpTest. Concurrent idempotent checkout, single charge, delayed success/failure, retries, restart, deadline, late success, expired holds and refund. |
| M4 event sync | PASS | EventPublisherTest, CatalogEventsTest, NotificationEventsTest and DeadLetterReplayTest. Database atomicity, Redpanda acknowledgement, retry and ordered versions, duplicate/stale protection, catalog replay. Invalid records are durably quarantined and repaired at their original offsets before later snapshots are applied. Actual Compose broker stop/start drained its backlog. Single-host durability only. |
| M5 spike protection | PASS | CatalogCacheTest and AdmissionHttpTest; cache generation and fallback, atomic Redis limits, per-product waiting room, queue expiry, bounded concurrency. Actual Compose catalog read during inventory pause and local k6 shedding (60 HTTP 429, no unexpected errors). |
| M6 deployed load test | PARTIAL | Six k6 modes passed locally in Slot 2, with actual RPS, p95, HTTP status counts and SQL conservation checks. A public VM, HTTPS endpoint and deployed k6 measurements remain pending. The [live runbook](../load/README.md) is ready. |
| M7 observability and AI ops | PASS | Prometheus 5/5 targets, Grafana provisioned dashboard, Loki correlated logs, actual authenticated MCP tool discovery and five invocations. Two real payment failure incidents, including a measured 0%→100% terminal-order failure comparison. Final patch verifies the evaluator-facing MCP and authenticated RED summary routes through the local gateway (401 without valid credentials, successful authorized calls). Production HTTPS verification pending. |
| G1 consumer chaos | PASS | Slot 3 local production Compose `SIGKILL` during an active purchase flow. Four catalog events queued during the outage, inventory accepted three further holds, the checkout confirmed and the next reserve received 409. Restart drained lag from 4 to 0 and the catalog reached the authoritative availability of 0. SQL reported difference 0 and oversold 0. |
| G2 DLQ and replay | PASS | Database-backed owner-local DLQs capture Redpanda coordinates, original key/value, event ID and failure metadata. Three deterministic failures quarantine the record while retaining the source offset. DeadLetterReplayTest verifies quarantine, a blocked later snapshot, in-place repair, source-offset progress and idempotent duplicate replay. See [operator recovery](../ARCHITECTURE.md#dead-letter-queue-and-controlled-replay). |
| Engineering and submission | PARTIAL | Source, test checkpoints, local Compose, demo page, GitHub Actions workflow and branch commits. GitHub metadata confirms public visibility and main as default. Slot 2 PR workflow 50869905196 and dev merge workflow 50869944973 both succeeded. External deployment and creation-after-unlock verification pending. |
| Bonus | FAIL | Intentionally excluded by scope. |

## Evaluator coverage

| Hook | Evidence |
| --- | --- |
| POST /api/eval/setup | FoundationTest checks disabled behavior. Buyer.setup asserts users, id and token. |
| GET /api/stores/:storeId/products | CatalogController, FoundationTest and CatalogEventsTest. Protected endpoint serves independent synchronized projection. |
| POST /api/cart/reserve | InventoryHttpTest checks reservation_id, validation, ownership, optional retries, contention and sold-out behavior. |
| POST /api/checkout and GET /api/orders/:id | SagaHttpTest sends 24 requests using a shared buyer/key, checks one ID and final state, ownership and conflicting reuse. |
| POST /api/payments/webhook | WebhookSignatureTest and SagaHttpTest cover raw bytes, altered whitespace, invalid headers and duplicates. Deployment uses the prescribed secret supplied privately through the environment. |

## Slot 1 verification history

- Foundation rerun — 1 test passed after correcting the JDBC schema parameter. A preliminary dependency build overlapped source creation and was rerun once sources existed.
- Inventory — 7 cumulative tests passed. The rollback test intentionally triggers a database constraint error and HTTP 500.
- Checkout — `mvn package` passed 15 tests, including five end-to-end saga tests. The provider outage test deliberately logs a retry.
- Docker — Compose config validated with the backbone profile. All five Java 17 service images built. An isolated local run with generated secrets and temporary loopback ports verified five healthy services, separate databases and gateway setup → reserve → checkout → CONFIRMED. The test removed its containers and volume. Optional Redis and Redpanda were not started.
- Final `mvn clean verify` — **17 passed, 0 failed, 0 errors, 0 skipped** in 1 min 59 s. Host Maven 3.9.11, JDK 21.0.2 targeting Java 17. Testcontainers ran PostgreSQL 17. InventoryHttpTest includes a confirm blocked across its deadline. SagaHttpTest includes an undelivered webhook retried after provider restart. See each module's target/surefire-reports after running.

| Suite | Passed |
| --- | ---: |
| WebhookSignatureTest | 1 |
| InventoryTest | 1 |
| SagaJobTest | 2 |
| FoundationTest | 1 |
| InventoryHttpTest | 6 |
| SagaHttpTest | 6 |

## Slot 2 verification

See [local-validation.md](local-validation.md) for checkpoint results, actual k6 measurements, SQL audits, broker restart and telemetry results. See [ai-ops.md](ai-ops.md) for timestamps and MCP evidence.
