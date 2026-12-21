# Slot 2 learning guide

## Follow one request

1. Nginx forwards POST /api/cart/reserve to ReservationController. Spring Security verifies the buyer JWT. CorrelationFilter accepts or generates the correlation UUID and populates MDC.
2. Admission.enter obtains a semaphore permit and calls admission.lua. Redis checks three rate counters and the queue head in one atomic script. A rejected attempt responds 429 with Retry-After; the buyer retries the same URL. Finally releases the local permit on every path.
3. Inventory.reserve deducts stock using the PostgreSQL conditional UPDATE from Slot 1. Same-row contention is serialized by PostgreSQL, and the quantity predicate is rechecked. The business transaction inserts the reservation and versioned outbox. No broker call is in that business transaction.
4. OutboxPublisher uses a transaction-scoped database advisory lock between publisher instances and selects only the oldest unpublished aggregate version. It waits for the Kafka acknowledgment then marks the row published. On broker failure it stores retry timing and leaves the event durable. The crash-after-ack window can cause duplicates.
5. EventSubscriber polls Redpanda and commits offsets after the handlers commit. Catalog Projection inserts event ID in processed_events and updates product availability only if the event version is newer. Full snapshots make stale versions harmless. A replay uses a new group and fresh tracking tables during maintenance.
6. CatalogReads reads the local store generation. Redis holds the list under that generation UUID; a projection transaction changes the generation before invalidating the previous key. A reader writing the old key after invalidation cannot alter the current generation. Redis failure falls back to local PostgreSQL.
7. Checkout stores the order and correlation, then SagaJob calls payment asynchronously. The mock provider persists one charge or cancellation tombstone. A signed callback chooses the confirmation or compensation branch. Inventory enforces expiry and final state. Checkout records confirmed or failed, publishes its event and notification worker inserts one mock delivery per order.
8. Prometheus scrapes HTTP histograms and business metrics. Alloy ships structured JSON to Loki with service labels. The MCP SDK exposes five authenticated, read-only tools that build validated queries to these sources.

## Explain these SQL and synchronization choices

| Mechanism | Why it exists |
| --- | --- |
| Conditional UPDATE on stock | Prevents selling more than remaining stock, under READ COMMITTED row locks |
| SELECT FOR UPDATE on reservation | Decides confirm, release, expire exactly once |
| UNIQUE reservation/order/idempotency constraints | Eliminates duplicate logical intents |
| Outbox UNIQUE aggregate key and version | Enforces monotonic state history and prevents duplicate state event rows |
| pg_try_advisory_xact_lock | Elects one local publisher transaction across instances, auto-released |
| NOT EXISTS earlier unpublished version | Avoids skipping a failed event before later versions |
| Processed event PRIMARY KEY and version predicate | Deduplicates the same event and rejects stale snapshots |
| store_generations UUID | Makes cached lists versioned without cross-system locks |
| Redis sorted sets + atomic Lua | Provides bounded per-product FIFO admission without retaining HTTP connections |
| stock_conservation view | Compares latest allocation with current available, active and confirmed sums |

## Walkthrough questions

**Consistency model.** Inventory provides strong correctness on its authoritative PostgreSQL row. Checkout coordinates service-owned transactions via a durable saga. The catalog and notifications are eventually consistent. Kafka messaging is at least once because a producer acknowledgment and PostgreSQL commit are independent. Idempotent consumers produce exactly one logical effect in their databases for duplicate deliveries.

**Hardest races.** Payment confirmation versus TTL uses inventory row lock plus database-time expiry. Outbox acknowledgment versus process crash uses persistent IDs with at-least-once delivery. Concurrent cache refresh versus invalidation uses a transactional generation UUID. Rate counters and waiting-room operations run atomically in Redis, while inventory correctness remains in PostgreSQL.

**Why Redpanda?** Kafka-compatible partition keys, consumer groups, persistent offsets and mature clients. Three fixed partitions distribute unrelated aggregates. A single partition serializes one hot product's events. Preserve topic partition count unless planning a migration.

**What breaks at 10×?** The hot stock row and JDBC connections serialize competing requests, and the single publisher per database and sequential acknowledgment limit event throughput. The semaphore and Redis admission reduce overload, while independent catalog reads keep inventory delays off the read path. Secondary risks include single-host failure, unbounded retained event history, consumer poison events, cache misses if Redis fills and backlogs after outage. Measure actual p95, RPS, backlog and conversion under the target load before tuning.

**How does AI Ops work?** The server is an actual authenticated MCP protocol endpoint. It queries only known services, metric expressions and log labels in a bounded time range. Terminal failed-order rate may spike while HTTP 5xx stay at zero because payment declines are business failures resolved asynchronously. The analysis returns observed correlation IDs, scrubbed structured fields and a potential cause with uncertainty.
