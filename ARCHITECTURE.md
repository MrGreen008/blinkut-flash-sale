# Blinkut architecture

## Deployment and request flow

The [Oracle Cloud deployment](https://blinkut-flash-sale.duckdns.org) runs the Docker Compose production configuration. Caddy terminates HTTPS on the host and forwards traffic to the loopback Nginx gateway. The gateway serves the Blinkut dashboard and AI Ops console and proxies the documented API, health and OpenAPI routes. The deployed application revision reported by the operator is `b079ca3474db73d333520b879bbe4c3b1dfdd997`. Availability checks are point-in-time evidence. See the [README](README.md) for the competition availability window and measured load-test limits.

```mermaid
flowchart LR
    Client["Buyer browser or evaluator"] -->|HTTPS| Caddy["Caddy · TLS termination"]
    Caddy -->|Loopback HTTP| Gateway["Nginx · UI and public gateway"]

    subgraph Stack["Blinkut Docker Compose network"]
        Gateway -->|Catalog reads| Catalog["Spring Boot · Catalog"]
        Gateway -->|Setup and reservations| Inventory["Spring Boot · Inventory"]
        Gateway -->|Checkout, orders and webhook| Checkout["Spring Boot · Checkout"]
        Gateway -. Public health .-> Payment["Spring Boot · Payment"]
        Gateway -. Public health .-> Notification["Spring Boot · Notification"]
        Gateway -->|Bearer-protected MCP and summary| MCP["Python · MCP"]

        Checkout -->|Authenticated hold checks and transitions| Inventory
        Checkout -->|Authenticated charge and cancel| Payment
        Payment -->|Signed HTTP callback| Checkout

        Catalog -->|Catalog database| Pg[("PostgreSQL · five owner databases")]
        Inventory -->|Inventory database| Pg
        Checkout -->|Checkout database| Pg
        Payment -->|Payment database| Pg
        Notification -->|Notification database| Pg
        Catalog -->|Versioned read cache| Redis[("Redis")]
        Inventory -->|Admission and waiting room| Redis

        Inventory -->|Inventory outbox| Broker[("Redpanda · keyed topics")]
        Checkout -->|Checkout outbox| Broker
        Payment -->|Payment outbox| Broker
        Broker -->|Inventory snapshots| Catalog
        Broker -->|Checkout transitions| Notification

        Prom["Prometheus"] -->|Scrapes Actuator| Catalog & Inventory & Checkout & Payment & Notification
        Alloy["Alloy"] -->|Reads Docker logs| Catalog & Inventory & Checkout & Payment & Notification
        Alloy -->|Pushes structured logs| Loki["Loki"]
        Grafana["Grafana · private dashboards"] -->|Queries metrics| Prom
        Grafana -->|Queries logs| Loki
        MCP -->|Read-only metrics queries| Prom
        MCP -->|Read-only log queries| Loki
    end
```

### Service boundaries

The gateway forwards public contract paths, selected health/OpenAPI endpoints and the static demonstration page. Clients present short-lived HS256 JWTs issued by the gated inventory setup. Catalog, checkout and inventory share a verification key, so each must be trusted as an issuer. Checkout calls inventory and payment using a separate opaque bearer token. The webhook has its own HMAC secret. Keep all three distinct. Private service ports are bound to loopback for development.

Each service runs Flyway against its own database and non-superuser role. Sharing one PostgreSQL cluster saves local resources and shares its failure domain. No cross-database reads or transactions. The test harness uses isolated schemas on ephemeral PostgreSQL.

| Authoritative writer | State | Downstream use |
| --- | --- | --- |
| Inventory | Stock and reservations | Catalog projection |
| Checkout | Orders and durable recovery work | Notifications |
| Payment | Charge decisions and delivery attempts | Signed HTTP callback to checkout |
| Catalog | Local product projection | Independent reads |
| Notification | Processed event IDs and mock delivery records | Durable demonstration sink |

Redpanda offers Kafka-compatible keyed partitions and offset replay with a single local broker process. PostgreSQL remains the authoritative writer. Redpanda stores acknowledged copies of the outbox events for independent consumers.

## Data model

The ER diagram shows the main workflow entities. Solid relationships represent foreign keys within one owner database. Dotted relationships compare identifiers across database boundaries and are enforced by the service protocol or projection rules.

```mermaid
erDiagram
    INVENTORY_STOCK ||--o{ INVENTORY_RESERVATION : "same-database stock FK"
    INVENTORY_RESERVATION ||..o| CHECKOUT_ORDER : "logical reservation ID"
    CHECKOUT_ORDER ||..o| PAYMENT_CHARGE : "logical order ID"
    CHECKOUT_ORDER ||..o| NOTIFICATION_RECORD : "logical terminal order ID"
    INVENTORY_STOCK ||..o| CATALOG_PRODUCT : "projected store and product key"
    NOTIFICATION_PROCESSED_EVENT ||--o| NOTIFICATION_RECORD : "same-database event FK"
```

| Owner database | Principal tables and constraints |
| --- | --- |
| Inventory | `stock` is keyed by `(store_id, product_id)`, with positive versions and `0 ≤ available ≤ seeded`. `reservations` references that key, requires positive quantity and a valid lifecycle status, and makes a supplied request key unique per buyer. An expiry index targets active holds. |
| Checkout | `orders` stores one order per reservation ID and one order per buyer/request key. Status, deadline and next-attempt fields drive the durable saga. |
| Payment | `charges` is keyed by order ID and constrains simulated payment status. A due-date index supports webhook retries. |
| Catalog | `products` is keyed by store/product and stores projected availability and version. `processed_events` deduplicates events and `store_generations` versions cached store reads. |
| Notification | `processed_events` deduplicates checkout records. `notifications` has a unique event foreign key and at most one terminal delivery record per order. |

Inventory, Checkout and Payment each own an `outbox` with unique event IDs and unique aggregate/version pairs. Catalog and Notification each own a `consumer_dead_letters` table keyed by consumer group and source coordinates. Buyer IDs are JWT subjects stored with reservations and orders. Evaluator token issuance creates no shared user table.

## Notification worker

The independent blinkut-notifications-v1 consumer group subscribes to checkout events. It creates one mock notification for a terminal CONFIRMED or FAILED order. Payment failures are reported after checkout compensation reaches FAILED, avoiding premature and duplicate customer notices. The processed event ID and unique order delivery record commit together. A log after commit is informational. The database record represents simulated delivery; there is no external messaging provider.

## Catalog projection and replay

Catalog consumes only blinkut.inventory.v1, using its own consumer group. Projection.apply validates the product identity against the aggregate key, inserts the event ID and upserts a full availability snapshot within one transaction. A duplicate ID does nothing. If a new ID carries an older version, the version predicate preserves the newer product state. The subscriber commits offsets after every successful batch, so a crash or commit failure redelivers events safely.

For a maintenance-window rebuild, stop every catalog instance, back up its database and truncate products, processed_events and store_generations in one catalog database transaction. Start catalog with a fresh CATALOG_GROUP value. Before starting, copy resolved dead-letter repairs into the fresh group as described below so retained poison records can be repaired at their original offsets. It consumes from earliest and writes only its own projection. Keep the gateway catalog route unavailable until it catches up. Retain the new group value for subsequent restarts. No payment or notification consumer participates. Replay requires retained history; disk and retention must be monitored.

## Dead-letter queue and controlled replay

Catalog and notification each own a PostgreSQL `consumer_dead_letters` queue. `EventSubscriber` persists invalid JSON/envelope/payload failures against the original Redpanda group, topic, partition and offset. The row preserves key, original value, event ID when readable, exception type, timestamps and a bounded attempt count. After three deterministic failures the record is quarantined; the consumer reconnects at a five-second interval and waits for an operator-provided repair. Transient database/broker failures continue the existing retry path. The source batch offsets remain uncommitted, including all later records, so inventory snapshots cannot be silently skipped. This deliberately stalls that consumer group until repair; other groups and inventory authority remain independent. The owner-local queue is consulted once per consumed record, adding one indexed database lookup.

An operator supplies a corrected full envelope in `replay_value` through the owning database, using authoritative outbox data. The consumer validates the broker key, readable original event ID/version and the catalog payload identity, then processes the replacement at the original source offset. A bad replacement returns the record to quarantine. A successful handler commits its normal idempotent effect and records `resolved_at` before acknowledging the batch. The replacement persists for redelivery after an offset-commit failure. This queue is database-backed rather than a second broker topic, so it can preserve the original offset without introducing a separate redrive stream or advancing over a poison record.

### Operator replay

SSH to the VM. Use the corresponding owner database (`catalog` for inventory events, `notification` for checkout events). List unresolved quarantines:

```sh
sudo docker compose -f compose.yaml -f compose.prod.yaml exec -T postgres psql -U postgres -d catalog -c \
  'SELECT consumer_group,source_topic,source_partition,source_offset,event_id,failure_type,attempts FROM consumer_dead_letters WHERE resolved_at IS NULL ORDER BY first_failed_at'
```

Inspect the selected row's `original_key`, `original_value` and event ID privately. Retrieve the event from the producer's outbox (`inventory` or `checkout` database) by its event ID, compare the full envelope and save the corrected JSON in `repaired.json` with restricted permissions. The corrected envelope must have the same event ID and version when readable, the same broker key, producer and event type, and the verified payload. An unreadable ID requires reconstructing the exact authoritative event. An absent broker key or unrecoverable event requires investigation with the consumer stopped; do not advance the offset.

Substitute the values from the selected row (the example uses catalog). The SQL literal is quoted by psql. Exactly one row should be queued for replay:

```sh
sudo docker compose -f compose.yaml -f compose.prod.yaml exec -T postgres psql -U postgres -d catalog \
  -v ON_ERROR_STOP=1 -v grp=blinkut-catalog-v1 -v topic=blinkut.inventory.v1 -v part=0 -v off=123 \
  -v repaired="$(cat repaired.json)" <<'SQL'
UPDATE consumer_dead_letters SET replay_value=:'repaired'
WHERE consumer_group=:'grp' AND source_topic=:'topic' AND source_partition=:part AND source_offset=:off
  AND attempts=3 AND resolved_at IS NULL AND replay_value IS NULL
RETURNING event_id, source_offset;
SQL
```

Recheck `resolved_at`, the product version/availability, and `rpk group describe`. If replay fails, the queue clears the rejected replacement and permits an operator to correct it. Never reset offsets past an unresolved event. For a fresh catalog group during a controlled projection rebuild, copy the old group's resolved repairs before starting it, substituting the actual old and new group values:

```sql
INSERT INTO consumer_dead_letters(consumer_group,source_topic,source_partition,source_offset,
    original_key,original_value,event_id,failure_type,attempts,replay_value)
SELECT 'new-catalog-group',source_topic,source_partition,source_offset,
    original_key,original_value,event_id,failure_type,attempts,replay_value
FROM consumer_dead_letters WHERE consumer_group='blinkut-catalog-v1'
    AND resolved_at IS NOT NULL AND replay_value IS NOT NULL;
```

## Admission and waiting room

The existing reserve endpoint first obtains a per-instance semaphore using tryAcquire. It never waits in an unbounded application queue. Redis runs admission.lua atomically across fixed one-second global, user and store-product counters plus sorted waiting queues. Every product uses the flash-product policy by default. When capacity is unavailable, a buyer gets an expiring queue entry, subject to per-product and global caps. The earliest expiry (first enqueue time, UUID lexical order for ties) determines the head within its product. Only that buyer may enter when capacity is restored. Clients retry the original request with the same JWT. Abandoned entries expire; the script removes expired entries before admission. Global counters bound throughput across products, with FIFO fairness within each product. No client holds a server connection while waiting.

HTTP 429 and Retry-After: 1 signal unavailable capacity, a full queue or Redis failure. The application fails closed when Redis admission is unavailable. A semaphore lease is always released in finally (including inventory conflicts and errors). Redis rate permits are counters that naturally expire, not persistent locks. The stock predicate still governs every admitted request. Compose has evaluation-friendly limits; integration tests opt into tighter ones. Redis uses a bounded memory policy that rejects new writes under pressure, avoiding eviction of admission counters. Tomcat and Hikari also have finite capacities and timeouts.

## Redis catalog cache

CatalogReads reads the store's generation UUID from PostgreSQL before accessing Redis. Projection updates change that UUID in the same transaction as the product snapshot and processed ID. After commit, the old key is deleted best-effort. A concurrent reader can repopulate an old key after deletion, but any subsequent reader observes the new database generation and ignores the obsolete key. Old values expire (15 seconds by default). Each cached list is limited to 1,000 products and 64,000 characters; Redis has a memory limit. An unreachable Redis instance falls back to the local PostgreSQL projection with a short client timeout. During replay, keep reads offline until the fresh projection has caught up.

## Reservation lifecycle

1. Setup upserts the product, acquiring its row lock. It rejects resetting stock while an ACTIVE reservation exists. Reseeding after settlement starts a fresh allocation and retains history.
2. Inventory.reserve runs at PostgreSQL READ COMMITTED. The conditional UPDATE checks available >= qty and deducts in one statement. A contender waits on the stock row, then PostgreSQL rechecks the predicate against the committed version. Zero affected rows becomes HTTP 409. The reservation, version increment and outbox row commit together.
3. Optional reserve keys use a transaction-scoped advisory lock on the buyer/key and a unique constraint. A hash collision can serialize unrelated keys but cannot conflate requests because the lookup uses exact values.
4. Inventory.transition locks the reservation by ID and authenticated owner. Terminal rows return immediately. The ACTIVE update checks clock_timestamp() after the lock wait. At the deadline, expiry wins. Confirm consumes the already deducted units. Release and expiry add them back once. Every terminal change advances the product version and stores an event in the same transaction.
5. ExpiryJob scans an indexed batch and delegates each row to a separate transactional service call. Two sweepers may discover the same row. Only the first transition can change it. A slow sweep can delay availability but cannot allow an expired confirmation.

Within one setup allocation, seeded units equal available plus ACTIVE and CONFIRMED quantities. Database checks prevent negative quantities and stock outside its allocation. The hot row is the first serialization point at 10× load. Contenders can occupy the JDBC pool, delaying other products and expiry. Admission now bounds in-flight reservations before they can exhaust the connection pool.

## Order lifecycle and recovery

1. OrderController checks for a replay by JWT subject and Idempotency-Key, then asks inventory to validate ownership and liveness. This check is advisory. TTL can win immediately afterward. Orders.create uses INSERT ON CONFLICT DO NOTHING, backed by unique constraints on reservation and on buyer/key. A duplicate reads the winner in the next READ COMMITTED statement. A conflict with another request returns 409.
2. The creation transaction commits PENDING, deadline, next_attempt and ORDER_PENDING together. No HTTP call holds that transaction open. SagaJob polls due rows. Orders.claim uses FOR UPDATE SKIP LOCKED and UPDATE RETURNING to lease a batch in one statement. A crash leaves work retryable after three seconds. Acknowledged charge requests sleep until the deadline. Unacknowledged requests retry with the same order ID.
3. Charges.charge chooses a simulated result and inserts once per order, with a delayed delivery timestamp and outbox event. The primary key freezes the first decision. WebhookJob leases callbacks, signs the serialized bytes, sends those same bytes and clears delivery_due only after acknowledgment. Failures retry after five seconds. Retries can overlap on slow batches. All partner operations tolerate duplicates.
4. WebhookController verifies HMAC before parsing JSON. Orders.payment atomically branches only from PENDING. Success before the database deadline moves to CONFIRMING. Failure, timeout or late success moves to CANCELLING. Duplicate callbacks cannot switch branches. The deadline governs payment acceptance. Once CONFIRMING, retries must resolve the inventory outcome even if the original deadline passes.
5. Successful confirmation commits CONFIRMED. If the HTTP response is lost, retrying reads the same terminal reservation. If expiry won, checkout enters CANCELLING. Compensation releases the hold, cancels or refunds payment and only then commits FAILED. If a release discovers an already confirmed reservation, it preserves the sale. A cancellation that beats the charge inserts a CANCELLED row to block it. A cancellation after success changes SUCCEEDED to REFUNDED once. A late callback cannot resurrect the order.

Business changes and versioned events share one local transaction. Lease, attempt and delivery metadata are operational bookkeeping. No distributed lock spans HTTP. A partner outage can delay settlement indefinitely. A single scheduled loop per service and bounded batches favor simplicity over spike throughput. The recovery guarantee assumes PostgreSQL durability and eventual partner availability.

## Observability

CorrelationFilter accepts a UUID X-Correlation-ID or creates one, echoes it, and places it in the logging context. Checkout stores the creation correlation with the order, SagaJob restores it before partner calls, Charges retains it and WebhookJob restores it before posting a signed callback. The order uses its persisted ID when constructing events even if a later callback carries a different request correlation. Inventory persists reservation correlation for expiry, and records the current request correlation in each inventory event. Subscribers install event correlation around their handlers.

Spring Boot emits Logstash-style JSON. Alloy selects application service containers in the Compose project and sends their logs to Loki. Prometheus scrapes the five private Actuator ports every five seconds. Grafana provisions the Blinkut dashboard and authenticated local access. RED metrics come from http.server.requests, while business counters distinguish successful reservations, sold-out, admission rejects, terminal checkout outcomes, payment decisions, refunds and compensation. The stock_conservation view accounts for the latest seed and confirmed quantities after its version so historical allocations cannot inflate sales. Consumer lag uses the Kafka client's maximum fetch lag gauge, so it can transiently differ from committed offset lag.

The authenticated Python MCP service is read-only. Its five tools query bounded Prometheus and Loki windows, summarize checkout errors alongside the preceding window, and trace correlation IDs. It returns measured estimates and explicit uncertainty when telemetry is missing. Tokens and raw log bodies are excluded from tool results. Host Caddy terminates HTTPS and Nginx forwards exact `/mcp` and `/ops/summary` paths, with a request limit, to the same bearer-protected MCP service. The summary returns a fixed ten-minute RED report for a whitelisted service. Evaluators get a private read-only bearer token. Grafana administration, Prometheus and Loki remain loopback-only.

## Persisted event contracts

Each producer owns an outbox. Every row has event_id (UUID), aggregate_key (text), version (positive bigint), event_type (text), payload (JSONB), occurred_at (timestamptz) and nullable published_at (timestamptz). Each aggregate has a unique increasing version. Use the producer and aggregate key together as the ordering scope. Events below describe the state **after** a change.

| Producer and key | event_type | JSON payload fields |
| --- | --- | --- |
| inventory, JSON array text [store_id, product_id] | STOCK_SEEDED, RESERVED, CONFIRMED, RELEASED, EXPIRED | store_id and product_id strings, available integer, reservation_id UUID or null on seed |
| checkout, order UUID text | ORDER_PENDING, ORDER_CONFIRMING, ORDER_CANCELLING, ORDER_CONFIRMED, ORDER_FAILED | id, reservation_id and owner_id UUIDs, status string without ORDER_ prefix |
| payment, order UUID text | CHARGE_SUCCEEDED, CHARGE_FAILED, CHARGE_CANCELLED, CHARGE_REFUNDED | order_id UUID, status string without CHARGE_ prefix |

These rows support reconstructing catalog availability from product snapshots. Slot 2 publishes existing outboxes to blinkut.inventory.v1, blinkut.checkout.v1 and blinkut.payment.v1. The envelope contains event_id, producer, event_type, schema_version (1), aggregate_key, version, occurred_at, correlation_id and payload. JSON array text is the inventory partition key. Partition count stays fixed to preserve key ordering. The topic initializer configures three partitions and unlimited time retention for reconstruction. Monitor disk usage on the single broker.

OutboxPublisher processes twenty rows per tick, one short database transaction per send. A transaction-scoped advisory lock serializes publishers in the same database. The oldest unpublished version gates every aggregate; unrelated aggregates can proceed while a failed row waits for next_attempt. Kafka all-acks and idempotent producer retries protect a producer session. Publication is at least once: a process can die after Kafka acknowledges and before PostgreSQL commits published_at. Retrying the same event_id is expected. HTTP callbacks have separate durable delivery state.

## Architectural trade-offs

| Decision | Benefit | Cost or limit |
| --- | --- | --- |
| PostgreSQL conditional stock updates and owner-local transactions | A single authoritative allocation governs concurrent reservations and expiry. | A hot store/product row serializes writes. Separate owner databases share one PostgreSQL cluster and its failure domain. |
| CQRS projection and generation-based Redis cache | Catalog reads remain independent of the inventory service and can fall back to the projection database. | Availability is eventually consistent. A catalog snapshot can be stale while a reservation is verified against inventory. |
| Transactional outbox and keyed Redpanda partitions | Atomic state/event writes, ordered snapshots and replay. | Publication is at least once, so receivers deduplicate. A poisoned record can block its consumer group until repair, and the single broker relies on local disk durability. |
| Durable HTTP saga and mock payment | Idempotent steps and leases support retry and compensation after process loss. | Partner outages can delay settlement. Scheduled batches favor simplicity, and the mock exercises no real payment processor. |
| Redis admission and bounded waiting | Caps limit queue and connection pressure before hot-row contention. | Admission fails closed when Redis is unavailable, even when authoritative inventory still has stock. |
| Single-host Compose and read-only operational tools | A small footprint and reproducible deployment with bounded support queries. | VM failure affects the stack. Scraped metrics are estimates, and correlated logs provide incident evidence without establishing causality by themselves. |
