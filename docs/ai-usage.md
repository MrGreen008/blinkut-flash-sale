# AI usage log

| Checkpoint | Assistance | Verification |
| --- | --- | --- |
| Intake | Codex inspected initial commit 6a44fd1, requested the absent brief and transcribed the supplied text into Markdown. | Reread the saved statement. Evaluator examples are field lists, not full schemas. |
| Foundation | Codex generated Maven modules, auth configuration, Compose and PostgreSQL test harness. | Corrected a schema URL error and reran startup tests. |
| Inventory | Codex implemented conditional updates, owner checks, idempotent terminal states and per-product events. | Exercised 100 competing HTTP requests, terminal races and an injected outbox failure on PostgreSQL. |
| Checkout | Codex implemented the persisted saga, mock decisions, retries, HMAC and compensations. | Verified duplicate checkout, failures, restart and late callbacks. Used random keys. |
| Review | Codex built the Java 17 images, exercised the gateway locally and documented contract assumptions. | See [traceability](traceability.md) for measured results. No external deployment, push or paid resources. |

The supplied statement is authoritative. The user supplied the missing brief and set the scope. Codex chose JDBC, a local gateway, polling leases and the unspecified JSON details documented in README. No token or cost estimate is inferred.
