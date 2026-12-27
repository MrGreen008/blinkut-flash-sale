# Requirements traceability

Scope is the [supplied brief](requirements.md). PASS records the evidence identified in the row. PARTIAL identifies a missing part of the evidence or implementation, and FAIL indicates absent or undemonstrated functionality. See the [historical local evidence](local-validation.md) and [public deployment evidence](#public-deployment-evidence).

| Requirement | Status | Evidence and limits |
| --- | --- | --- |
| M1 services, contracts, auth | PASS | Five runnable Java services, service databases, Flyway, JWT and internal authentication, public gateway OpenAPI links, documented event envelopes, HMAC. Evaluator setup remains opt-in. |
| M2 inventory | PASS | Inventory and InventoryHttpTest. PostgreSQL conditional deduction, terminal row locks, TTL, constraints and rollback. 100 requests on 32 threads for 17 units gave 17 unique successful reservations, 83 HTTP 409 responses, zero remaining and zero oversold. No claim about the external hammer test. |
| M3 saga | PASS | Orders, SagaJob, Charges, WebhookJob, WebhookSignatureTest, SagaJobTest and SagaHttpTest. Concurrent idempotent checkout, single charge, delayed success/failure, retries, restart, deadline, late success, expired holds and refund. |
| M4 event sync | PASS | EventPublisherTest, CatalogEventsTest, NotificationEventsTest and DeadLetterReplayTest. Database atomicity, Redpanda acknowledgement, retry and ordered versions, duplicate/stale protection, catalog replay. Invalid records are durably quarantined and repaired at their original offsets before later snapshots are applied. Actual Compose broker stop/start drained its backlog. Single-host durability only. |
| M5 spike protection | PASS | CatalogCacheTest and AdmissionHttpTest; cache generation and fallback, atomic Redis limits, per-product waiting room, queue expiry, bounded concurrency. Actual Compose catalog read during inventory pause and local k6 shedding (60 HTTP 429, no unexpected errors). |
| M6 deployed load test | PARTIAL | Six k6 modes passed locally with SQL conservation checks. Initial deployed runs recorded RPS, p95 and error counts. The production SQL conservation audit for the four seeded stores remains unrecorded. |
| M7 observability and AI ops | PASS | Local verification includes Prometheus 5/5 targets, Grafana, Loki correlation, five authenticated MCP calls and measured checkout incident comparisons. The live console returned 200 and unauthenticated requests to both MCP and the RED summary returned 401. |
| G1 consumer chaos | PASS | Slot 3 local production Compose `SIGKILL` during an active purchase flow. Four catalog events queued during the outage, inventory accepted three further holds, the checkout confirmed and the next reserve received 409. Restart drained lag from 4 to 0 and the catalog reached the authoritative availability of 0. SQL reported difference 0 and oversold 0. |
| G2 DLQ and replay | PASS | Database-backed owner-local DLQs capture Redpanda coordinates, original key/value, event ID and failure metadata. Three deterministic failures quarantine the record while retaining the source offset. DeadLetterReplayTest verifies quarantine, a blocked later snapshot, in-place repair, source-offset progress and idempotent duplicate replay. See [operator recovery](../ARCHITECTURE.md#dead-letter-queue-and-controlled-replay). |
| Engineering and submission | PASS | Source, Compose, browser acceptance test, architecture, AI usage and verification documentation. GitHub reports public visibility, default branch `main` and creation on December 21, 2026 at 14:10:51 IST, after the 00:00 IST cutoff. Public HTTP checks verified current availability. |
| Bonus | FAIL | Intentionally excluded by scope. |

## Public deployment evidence

The final public smoke checks returned HTTP 200 for the homepage, AI Ops console, five health routes (all `UP`) and three OpenAPI documents. Unauthenticated MCP initialization and the unauthenticated operational summary both returned HTTP 401. These checks did not change inventory, create orders or restart services.

The operator recorded five initial k6 scenarios on December 26, 2026 UTC against the live gateway at revision `86df5f0`. The test VM was AMD E5 Flex with 1 OCPU and 8 GB RAM. All configured thresholds passed.

| Mode | Requests | Requests/s | p95 (ms) | Unexpected errors | HTTP 409 | HTTP 429 | Reserved | Confirmed |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Health | 65 | 12.55 | 49.89 | 0 | 0 | 0 | 0 | 0 |
| Workflow | 279 | 27.20 | 67.30 | 0 | 252 | 0 | 5 | 5 |
| Reserve | 1,762 | 168.37 | 63.31 | 0 | 1,753 | 0 | 8 | 0 |
| Catalog | 3,464 | 215.84 | 52.88 | 0 | 0 | 0 | 0 | 0 |
| Spike | 1,615 | 144.64 | 47.77 | 0 | 1,604 | 0 | 10 | 0 |

The measured unexpected-error rate was 0% in each scenario. HTTP 409 is an expected sold-out outcome in these workloads. No higher-VU run was recorded. The latest public deployment has been smoke-checked. Authoritative production `oversold_units` and stock-conservation results for these seeded stores have not been recorded, so the HTTP results alone leave M6 partial. See the [k6 and audit procedure](../load/README.md#public-deployment-runbook).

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
