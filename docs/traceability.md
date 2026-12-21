# Requirements traceability

Scope is the [supplied brief](requirements.md) as of the end of Slot 1. PASS means locally demonstrated within the stated scope. PARTIAL means some pieces are present. FAIL means absent or undemonstrated. These are engineering assessments, not competition scores.

| Requirement | Status | Evidence and limits |
| --- | --- | --- |
| M1 services, contracts, auth | PASS | Five Boot applications, service-specific Flyway migrations, SecurityConfig, SpringDoc /v3/api-docs, [event definitions](../ARCHITECTURE.md) and FoundationTest. Evaluator setup is explicitly opt-in. |
| M2 inventory | PASS | Inventory and InventoryHttpTest. PostgreSQL conditional deduction, terminal row locks, TTL, constraints and rollback. 100 requests on 32 threads for 17 units gave 17 unique successful reservations, 83 HTTP 409 responses, zero remaining and zero oversold. No claim about the external hammer test. |
| M3 saga | PASS | Orders, SagaJob, Charges, WebhookJob, WebhookSignatureTest, SagaJobTest and SagaHttpTest. Concurrent idempotent checkout, single charge, delayed success/failure, retries, restart, deadline, late success, expired holds and refund. |
| M4 event sync | PARTIAL | Transactional versioned outboxes in three writer databases. A forced PostgreSQL outbox failure rolls back inventory. Publisher, consumers, sync latency and replay remain open. |
| M5 spike protection | PARTIAL | Catalog reads an independent database. Projection is empty. Redis is optional infrastructure. Limits, 429 with Retry-After, waiting room, backpressure and cache invalidation remain open. |
| M6 deployed load test | FAIL | No k6 run, deployment, RPS, p95 or deployment error-rate evidence. The correctness test is local. |
| M7 observability and AI ops | PARTIAL | Health, Micrometer and Prometheus endpoint. Correlated structured logs, dashboards, Loki and read-only MCP remain open. |
| G1 consumer chaos | FAIL | No consumer exists. Checkout restart evidence only covers saga recovery. |
| G2 DLQ and replay | FAIL | Deferred. |
| Engineering and submission | PARTIAL | Source, docs, tests and local Compose verified. No deployment or push. Repository visibility and creation after unlock unverified. |
| Bonus | FAIL | Intentionally excluded by scope. |

## Evaluator coverage

| Hook | Evidence |
| --- | --- |
| POST /api/eval/setup | FoundationTest checks disabled behavior. Buyer.setup asserts users, id and token. |
| GET /api/stores/:storeId/products | CatalogController and FoundationTest. Protected endpoint, no synchronized data. |
| POST /api/cart/reserve | InventoryHttpTest checks reservation_id, validation, ownership, optional retries, contention and sold-out behavior. |
| POST /api/checkout and GET /api/orders/:id | SagaHttpTest sends 24 requests using a shared buyer/key, checks one ID and final state, ownership and conflicting reuse. |
| POST /api/payments/webhook | WebhookSignatureTest and SagaHttpTest cover raw bytes, altered whitespace, invalid headers and duplicates. Deployment uses the prescribed secret supplied privately through the environment. |

## Verification history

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
