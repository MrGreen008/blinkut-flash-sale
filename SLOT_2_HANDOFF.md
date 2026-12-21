# Slot 2 handoff

Read [requirements](docs/requirements.md), [README](README.md), [architecture](ARCHITECTURE.md), [traceability](docs/traceability.md), [measured local evidence](docs/local-validation.md), [AI ops guide](docs/ai-ops.md) and [learning guide](docs/slot-2-learning-guide.md).

## Branch state

- Slot 1 independently verified 17/17 tests. Baseline f17e35b is on dev and origin/dev. The existing feature/slot-2-event-driven-platform was fast-forwarded from dev before implementation.
- Verified checkpoints are on the remote feature branch. main remains at its original history. Merge to dev requires the user's explicit approval. No external deployment or resources were purchased.
- The prescribed test webhook key from the competition brief must be provided privately at runtime. The literal was removed before the first commit.

## Implemented

- Ordered, bounded, at-least-once Redpanda publication from the existing outbox tables with acknowledged delivery, retry metadata and persistence.
- Versioned catalog CQRS, transactional deduplication, isolated replay, Redis generation-key caching and fallback.
- Atomic global/user/product rate limits, bounded FIFO waiting room, expiry, in-flight semaphore, 429 with Retry-After and bounded server/database resources.
- Durable terminal-order mock notifications.
- Structured correlation IDs through sync and async calls, Prometheus metrics, Grafana dashboard, Loki/Alloy collection and authenticated read-only MCP.
- Single-host Compose configuration, minimal demo page, production port override, GitHub Actions and six local k6 modes with SQL conservation audit.

## Final evidence

- Maven clean verify passed 24/24 tests, including the original 17, in 4 min 2 s; zero failures, errors or skips.
- Python unittest discovery passed 5/5 tests.
- Java 17 Compose rebuilt and completed a confirmed gateway purchase; catalog projection, notification, broker restart recovery and all five MCP tools were verified.
- Six local k6 modes passed with zero oversell and zero conservation difference; 60 intentional HTTP 429s in the controlled shedding run.
- See docs/traceability.md for requirement assessments and docs/local-validation.md for throughput, p95 and status counts.

## Run locally

1. Install Java 17+, Maven 3.9, Docker Desktop/Engine and Python 3.12. On the original Windows host Maven 3.9.11 was cached under `~/.m2/wrapper/dists`; the host JDK was 21 configured with release 17.
2. Copy .env.example to .env, privately generate independent random values for every secret, set EVAL_ENABLED=true for an isolated evaluator run and FAILURE_PERCENT=0 for happy-path demonstrations.
3. Run `docker compose up --build -d`, then `docker compose ps`. Open http://localhost:8080, seed an isolated test store, browse, reserve, checkout, and track status. Health and OpenAPI links are on that page.
4. Run `mvn clean verify` and `python -m unittest discover -s ops-mcp -v` for tests. Follow load/README.md to run k6, then audit inventory using load/audit.sql.
5. View Grafana at http://localhost:3000 as admin with GRAFANA_ADMIN_PASSWORD. Select Blinkut / Blinkut flash sale. Query Loki using a UUID in `{service=~"checkout|inventory|payment"} | json | correlation_id="<uuid>"`.
6. Export MCP_TOKEN privately and invoke `python ops-mcp/client.py list`. Configure an MCP client to use Streamable HTTP at http://127.0.0.1:8000/mcp with a bearer header. The AI ops guide specifies the five tools and recorded incident time ranges.

## Important classes

| Owner | Classes / files |
| --- | --- |
| common | OutboxPublisher, EventEnvelope, EventSubscriber, Correlation, CorrelationFilter, HttpClients, SafeDataErrors |
| inventory | Inventory, ExpiryJob, Admission, admission.lua, InventoryTelemetry, stock_conservation |
| catalog | Projection, CatalogReads, CatalogEvents |
| checkout | Orders, SagaJob, Partners, WebhookController |
| payment | Charges, WebhookJob |
| notification | Notifications, NotificationEvents |
| AI ops | ops-mcp/server.py, telemetry.py and client.py |

## Remaining and trade-offs

- Single PostgreSQL cluster, single Redpanda node and single Redis instance share the VM failure domain. Topic history is retained without a time cutoff for replay; monitor disk capacity and plan archival. Replay requires a catalog maintenance window. Poison events block progress until investigated. Dedicated DLQ/replay tooling and additional bonus features are deferred.
- Redis queue entries are ephemeral and expire or reset if Redis restarts. During Redis unavailability admission fails closed and catalog falls back to PostgreSQL. The semaphore and Redis counters do not replace authoritative stock checks.
- The hot stock row, bounded database pool, single publisher per database, and sequential send acknowledgments are potential throughput bottlenecks. Delivery is at least once with deduplicated database effects.
- The public gateway accepts the original required endpoints. The brief does not specify callback JSON or the users field type; assumptions remain in README. The original remote evaluator has not been run.
- Slot 3 needs actual VM provisioning and domain/TLS, private firewall configuration, backups, evaluator deployment secret, deployment-scale k6 results (including server capacity and SQL invariant), verify repository creation against the brief unlock time (GitHub metadata confirms public visibility), and any competition submission. Do not start Slot 3 or merge without approval.
