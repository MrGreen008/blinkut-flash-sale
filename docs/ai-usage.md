# AI usage log

| Checkpoint | Assistance | Verification |
| --- | --- | --- |
| Intake | Codex inspected initial commit 6a44fd1, requested the absent brief and transcribed the supplied text into Markdown. | Reread the saved statement. Evaluator examples are field lists, not full schemas. |
| Foundation | Codex generated Maven modules, auth configuration, Compose and PostgreSQL test harness. | Corrected a schema URL error and reran startup tests. |
| Inventory | Codex implemented conditional updates, owner checks, idempotent terminal states and per-product events. | Exercised 100 competing HTTP requests, terminal races and an injected outbox failure on PostgreSQL. |
| Checkout | Codex implemented the persisted saga, mock decisions, retries, HMAC and compensations. | Verified duplicate checkout, failures, restart and late callbacks. Used random keys. |
| Review | Codex built the Java 17 images, exercised the gateway locally and documented contract assumptions. | See [traceability](traceability.md) for measured results. No external deployment, push or paid resources. |

The supplied statement is authoritative. The user supplied the missing brief and set the scope. Codex chose JDBC, a local gateway, polling leases and the unspecified JSON details documented in README. No token or cost estimate is inferred.

## Slot 2

| Checkpoint | AI assistance and verification |
| --- | --- |
| Repository and baseline | Inspected staged Slot 1 files and fetched existing branches. Reran 17 tests, removed the fixed competition secret literal from the public requirements document while retaining the signature contract. Committed f17e35b to dev and fast-forwarded the feature branch. |
| Outbox | Added Kafka-compatible publisher, retry metadata, monotonic ordering and durable topics. Verified with real Redpanda and PostgreSQL. |
| Catalog and cache | Implemented full-snapshot projection, durable event deduplication, replay and Redis generation keys. Verified independent reads, stale snapshots and Redis outage. |
| Admission and notifications | Implemented atomic Lua counters/queue, local bounded permits and mock notifications. Tested queue behavior, contract status and event duplicates. |
| Observability and MCP | Added correlation propagation, business metrics, Grafana, Loki/Alloy and SDK-based MCP. Pinned compatible SDK dependencies after the first image import failed. Ran real protocol discovery, calls and two recorded incidents. |
| Final review | Added demonstration UI, CI, reproducible k6 modes, conservation SQL and deployment preparation. Verified six local k6 modes. Investigated an initial full-suite failure caused by Docker remapping a Testcontainers port on restart and Redis auto-health on the test classpath. Retested broker restart through actual Compose and corrected health configuration. Final 24 Maven and five Python tests passed; rebuilt Compose health and purchase passed. |

All Git writes were ordinary commits and pushes authorized by the user. No external deployment or paid resource purchase.

## Slot 3

Codex fast-forwarded the existing release feature branch from merged dev, checked GitHub Actions outcomes, reviewed evaluator mappings and the existing concurrency, saga and event tests, and preserved the working application code. AI assistance hardened production Compose logging and readiness, documented an Ubuntu VM/TLS and deployed k6 procedure, and prepared the technical walkthrough. Local verification outcomes are recorded in [local-validation.md](local-validation.md). The user confirmed no authorized VM is available. Deployment and deployed load testing remain pending, with no cloud purchase or submission.

### Final OCI patch

The user selected OCI Always Free Ampere A1 and authorized the feature-branch patch. Codex inspected exact image manifests, replaced only the incompatible Java runtime base, implemented owner-local dead-letter quarantine and in-place replay, exposed the authenticated read-only MCP and RED summary through the gateway, and updated deployment/operator instructions. Existing application dependency versions were preserved. Local regression and focused replay results, dependency-download failures and the scope of ARM verification are recorded in [local-validation.md](local-validation.md). No cloud resources were created.

## Final frontend and submission

Codex helped implement the Bootstrap frontend and verified themes, checkout, OpenAPI, AI Ops and responsive layouts in a local browser. The [UI report](ui-verification.md) records the 25 acceptance checks. The operator independently verified the live deployment.

For final submission documentation, Codex checked Compose routes, Flyway ownership and constraints, GitHub metadata, and reachable Git history for credentials. It documented the architecture, data model, design trade-offs and measured test limits. The final production checks used the public HTTP endpoints without changing production data or infrastructure. See [public evidence](traceability.md#public-deployment-evidence).
