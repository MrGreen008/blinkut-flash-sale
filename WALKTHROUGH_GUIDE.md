# Blinkut technical walkthrough

Read the [brief](docs/requirements.md), [architecture and event schemas](ARCHITECTURE.md), [API and deployment guide](README.md), and [verification evidence](docs/local-validation.md). The implementation is Java 17 with JDBC, Spring transactions, PostgreSQL, Redpanda and Redis. The demo at `/` exercises the same public routes as the evaluator.

## Where to navigate in the code

| Service | Classes and important methods |
| --- | --- |
| Inventory | `SetupController.setup` seeds and issues JWTs. `ReservationController.reserve` applies `Admission.enter`, then `Inventory.reserve`. `Inventory.seed`, `transition`, `due` and `ExpiryJob` handle allocation changes and TTL. `InventoryTelemetry` reads conservation metrics. |
| Checkout | `OrderController.checkout` checks idempotency and hold ownership. `Orders.create`, `payment`, `claim`, `advance` persist the saga. `SagaJob` drives work using `Partners`. `WebhookController.webhook` validates the callback. |
| Payment | `ChargeController`, `Charges.charge`, `Charges.cancel` and `WebhookJob` persist a mock decision, retry signed delivery and refund/cancel once. |
| Catalog | `CatalogEvents` subscribes to inventory events. `Projection.apply` deduplicates and updates snapshots. `CatalogReads` resolves generation-key caches, and `CatalogController` returns the product list. |
| Notification | `NotificationEvents` subscribes to orders. `Notifications.process` commits one terminal-order mock delivery. |
| Common | `SecurityConfig`, `HttpClients`, `WebhookSignature`, `OutboxPublisher`, `EventSubscriber`, `EventEnvelope`, `CorrelationFilter` and `Correlation`. |
| Ops | `ops-mcp/server.py` exposes authenticated read-only tools, `telemetry.py` queries metrics/logs, and `client.py` invokes the protocol. Grafana dashboard is in `infra/grafana/dashboards`. |

## Purchase lifecycle and transaction boundaries

1. The evaluator seeds `(store_id, product_id)` and receives buyer UUIDs and JWTs. Setup locks/upserts the stock row, checks for active holds and writes a `STOCK_SEEDED` event in the inventory transaction.
2. The buyer sends reserve with a token. Admission acquires a nonblocking semaphore permit and Redis Lua checks the global, user and product counters and waiting queue. A rejected request receives 429 plus `Retry-After: 1`. Once admitted, inventory executes this conditional SQL in a transaction:

   ```sql
   UPDATE stock SET available=available-?, version=version+1
   WHERE store_id=? AND product_id=? AND available>=?;
   ```

   Zero updated rows yields 409. Success inserts the ACTIVE reservation with `clock_timestamp()` expiry and a versioned outbox snapshot before commit. The optional reserve key serializes retries of the same buyer/key with a transaction advisory lock.
3. The buyer posts checkout with the reservation ID and a required Idempotency-Key. Checkout checks the inventory owner and liveness over authenticated HTTP. In its own transaction, `Orders.create` inserts the PENDING order with `ON CONFLICT DO NOTHING`, unique buyer/key and reservation constraints, a deadline and an outbox event. It returns the existing order for a matching replay.
4. Saga work is leased using `FOR UPDATE SKIP LOCKED` and a deadline/retry timestamp. HTTP calls happen after the claim transaction. Payment stores one charge per order and schedules its delayed callback. The callback bytes are signed as `HMAC-SHA256(secret, timestamp + "." + raw body)`.
5. Checkout verifies the signature before parsing. `Orders.payment` updates only a PENDING row and chooses CONFIRMING only for success before the database deadline. The saga then requests inventory confirmation. `Inventory.transition` locks the reservation with `SELECT ... FOR UPDATE`, checks `clock_timestamp()` after obtaining the lock and updates exactly once. A successful confirmation consumes the units already held. Checkout records CONFIRMED and its event in one transaction.
6. On failure, timeout or expiry, the saga releases the hold and cancels/refunds the charge. Released/expired holds add their quantity back exactly once. The order reaches FAILED only after compensation. If confirmation already won, preserve the sale. A late success cannot reopen a terminal order.
7. The outbox publisher waits for broker acknowledgement before marking each row published. Full inventory snapshots carry an increasing version and stable product partition key. Catalog commits its processed-event ID, product snapshot and cache generation together. Notifications independently record a terminal order once. The broker offset commits after successful handling, so redelivery is safe.

## Interview questions and answers

1. **How is zero oversell guaranteed?** The conditional stock UPDATE serializes contenders on the authoritative PostgreSQL row and rechecks the committed predicate. Stock, reservation and outbox commit atomically. Redis only controls admission.
2. **What does the conservation equation mean?** For the latest allocation, seeded = available + active + confirmed. Expired and released holds return to available. The inventory view excludes confirmed quantities from older seed versions.
3. **Why use READ COMMITTED?** The conditional update and explicit row locks are sufficient for the per-stock invariant. Concurrent transactions see the row after the winning update; higher isolation would add retries without removing the hot row.
4. **What if expiration and confirmation overlap?** Both lock the same reservation. The expiry comparison uses the database clock after the wait. Once a terminal status wins, subsequent calls return it without changing stock again.
5. **What happens when a successful reserve response is lost?** A retry with the same optional buyer/key retrieves the earlier reservation. Without a key, the API treats it as a new purchase intent.
6. **Why check ownership twice in checkout?** The initial partner check prevents using another buyer's hold. The final confirm/release call is also owner-scoped. An initial ACTIVE read is advisory because TTL can expire afterward.
7. **How do duplicate checkouts behave?** Unique reservation and buyer/key constraints plus conflict-aware insertion yield one order. A matching replay returns the same ID/status. A conflicting reservation or key receives 409.
8. **Why a saga instead of a distributed transaction?** Each owner commits locally. Persisted states express intended progress and allow safe retries/compensation when a partner is temporarily unavailable. There is no XA transaction across HTTP.
9. **Can payment be charged twice after a timeout?** Payment has a unique order ID and stores the first decision. If cancellation arrives first, it creates a CANCELLED tombstone; if success arrived first, it transitions to REFUNDED once.
10. **What if confirmation succeeds but the HTTP response is lost?** Repeating the inventory operation returns the winning CONFIRMED status. The checkout job can then commit its terminal state.
11. **What prevents forged or duplicate callbacks?** HMAC verification uses the exact raw bytes and constant-time digest comparison. The PENDING-only guarded update makes valid replay harmless. The documented protocol has no independent timestamp cutoff.
12. **Why an outbox?** The business update and event row share one PostgreSQL transaction. A crash before commit rolls back both. A crash after broker acknowledgment may repeat the same event ID; consumers deduplicate.
13. **Why Redpanda?** Kafka compatibility gives partition-key ordering, independent groups and retained offset replay with one lightweight broker process. The chosen single-node setup is economical and has one broker failure domain.
14. **How is per-product ordering preserved?** Product versions advance with the locked stock row. The publisher gates each aggregate on its earliest unpublished row, sends key-stable snapshots and acknowledges before moving on. Partition count stays fixed.
15. **How are duplicates and stale events handled?** The catalog records event IDs in the projection transaction and only upserts newer versions. Notification records are unique per order. A full catalog rebuild uses an empty projection and a new group from earliest retained offsets.
16. **What if an event is malformed?** The owner-local dead-letter queue captures the original broker coordinates and payload, and quarantines after three deterministic failures. The consumer group waits at the original offset until an operator provides a reviewed repair. The repaired event is handled idempotently before offsets advance, so later snapshots cannot bypass it.
17. **How is cache invalidation safe during races?** The database generation changes with the projection. An old reader may write a cache key after invalidation, but later readers use the new generation. Obsolete keys expire. Redis outage falls back to PostgreSQL.
18. **Why keep catalog available when inventory fails?** Catalog reads its own database and optional Redis, populated asynchronously from inventory snapshots. It can serve a stale projection during a partition; reserve always checks inventory authority.
19. **How is a festival spike shed?** Atomic Redis limits and bounded queues enforce global/user/product throughput. A per-instance semaphore and finite HTTP/JDBC pools limit work. Clients retry 429 using the same token.
20. **What breaks first at 10×, and how would you observe it?** The hottest stock row and JDBC pool can saturate, followed by the serial outbox publisher and scheduled saga batches. Watch p95, rejection counters, pool pressure, backlog, consumer lag and checkout completion time. Scale cold keys/services independently, measure before changing bounds and avoid changing the stock invariant. Prometheus, Loki, Grafana and MCP correlate metrics with actual incidents (see [AI ops evidence](docs/ai-ops.md)). No deployed throughput has been measured yet.
