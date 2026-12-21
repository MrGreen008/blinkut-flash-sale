# Blinkut Flash Sale

Java 17 · Spring Boot 3 · PostgreSQL · Maven. [Competition brief](docs/requirements.md) · [Architecture](ARCHITECTURE.md) · [Slot 2 plan](docs/slot-2-plan.md) · [Evidence](docs/traceability.md) · [AI usage](docs/ai-usage.md) · [Slot 2 handoff](SLOT_2_HANDOFF.md).

## Local development

Run `mvn clean verify` with Java 17+, Maven 3.9 and Docker Desktop or Docker Engine available. Testcontainers uses real PostgreSQL 17, Redpanda, Redis and temporary secrets. Run `python -m unittest discover -s ops-mcp -v` for the AI ops unit tests.

Copy `.env.example` to `.env`. Generate a different random value for every password, JWT_SECRET, INTERNAL_TOKEN, WEBHOOK_SECRET and MCP_TOKEN. Use at least 32 random bytes encoded as hex. Keep the file private. For competition deployment only, supply the prescribed webhook value from the original brief through WEBHOOK_SECRET. The literal is intentionally omitted from Git. Set EVAL_ENABLED=true only in an isolated evaluator environment.

Run `docker compose up --build -d` then `docker compose ps`. The public API and demonstration page are at http://localhost:8080. Service health and OpenAPI links are on the landing page. The default stack includes PostgreSQL, Redpanda, Redis, Prometheus, Grafana, Loki, Alloy and MCP. PostgreSQL initializes roles and databases on first volume creation only.

| Module | Local port | Responsibility |
| --- | --- | --- |
| catalog | 8081 | CQRS projection and Redis cache |
| inventory | 8082 | Evaluator setup, stock, reservations, TTL and admission |
| checkout | 8083 | Orders, payment callbacks and saga recovery |
| payment | 8084 | Mock charges and webhook delivery |
| notification | 8085 | Idempotent mock notifications |
| Grafana | 3000 | Login with admin and GRAFANA_ADMIN_PASSWORD |
| Prometheus | 9090 | Private metrics queries |
| Loki | 3100 | Private structured logs |
| MCP | 8000 | Authenticated read-only AI operations |

For standalone startup use `java -jar inventory/target/inventory-1.0-SNAPSHOT-exec.jar` or another module's executable. Export DB_URL (JDBC), DB_USER, DB_PASSWORD and that service's environment entries from compose.yaml. Use a separate empty PostgreSQL database for each app. Internal URLs default to localhost. Flyway runs at startup. Compose enables EVENTS_ENABLED for the producers and consumers, CACHE_ENABLED for catalog, and ADMISSION_ENABLED for inventory. Standalone mode requires setting the corresponding flags and BROKER_URL or REDIS_HOST when using these features.

## Operational configuration

| Variable | Compose default | Purpose |
| --- | --- | --- |
| RESERVATION_TTL_SECONDS | 120 | Inventory hold lifetime |
| PAYMENT_TIMEOUT_SECONDS | 30 | Checkout decision deadline |
| PAYMENT_DELAY_MS / FAILURE_PERCENT | 1000 / 0 | Mock latency and failing decisions |
| RESERVE_GLOBAL_RPS | 3000 | Global admitted requests per fixed second |
| RESERVE_USER_RPS | 500 | Buyer-specific throughput |
| RESERVE_PRODUCT_RPS | 1000 | Store-product throughput |
| RESERVE_IN_FLIGHT | 64 | Per-instance concurrent reserve operations |
| WAITING_PRODUCT_CAP / WAITING_GLOBAL_CAP | 128 / 2048 | Queue bounds |
| WAITING_TTL_MS | 15000 | Queue entry lifetime |
| CACHE_TTL_SECONDS | 15 | Obsolete cache entry lifetime |
| CATALOG_GROUP | blinkut-catalog-v1 | Consumer group (change for controlled replay) |

Additional app environment settings include OUTBOX_RETRY_MS (1000), OUTBOX_POLL_MS (100), HTTP_CONNECT_TIMEOUT_MS (1000), HTTP_READ_TIMEOUT_MS (2000), DB_POOL_SIZE (12), HTTP_THREADS (100), HTTP_QUEUE (100), HTTP_CONNECTIONS (300). These are passed by Compose and can be set in the environment. [Operational and MCP instructions](docs/ai-ops.md) and [load scripts](load/README.md) contain reproducible demonstrations.

## Single-VM deployment preparation

On a VM with Docker Engine and Compose v2.24+, clone the verified branch, create the private environment file, then run:

```sh
docker compose -f compose.yaml -f compose.prod.yaml config --quiet
docker compose -f compose.yaml -f compose.prod.yaml up -d --build
docker compose -f compose.yaml -f compose.prod.yaml ps
```

The production override removes direct application ports. Configure a TLS reverse proxy on the host to forward a public HTTPS domain to 127.0.0.1:8080. Keep database, Redis, broker and private telemetry/MCP ports off the public firewall. Access Grafana and MCP over an authenticated SSH tunnel. Preserve and back up the named PostgreSQL and Redpanda volumes. The setup flag and prescribed test signing key belong only in the isolated evaluator environment. Alloy needs the Docker socket for log collection and is an infrastructure-trusted container. A read-only mount does not restrict Docker API capabilities; do not expose its listener publicly. The MCP container has no Docker socket or database credentials.

The local Compose run used a single broker and one PostgreSQL cluster. High availability and external TLS/firewall/deployment verification remain for Slot 3.

## Wire assumptions

The [brief](docs/requirements.md) fixes field names and selected HTTP outcomes. These additional choices make the examples executable.

- JSON over HTTP. Successful evaluator calls return 200. IDs for store and product are nonblank strings up to 128 characters. Generated users, reservations and orders use UUIDs. Users is an integer count from 1 to 100000. Stock and quantity are integers.
- Setup is unauthenticated behind the flag, returns 404 when disabled and rejects resets with active holds (409). Tokens last one hour. Send `Authorization: Bearer <token>` for catalog, reserve, checkout and order reads. Missing or invalid credentials return 401. Another buyer's resource returns 404.
- Catalog returns an array of `{product_id,available}`. Reserve takes a positive qty and returns only reservation_id. Missing stock and insufficient stock both return 409. Optional Idempotency-Key on reserve allows safe retries. Without it every reserve is a new intent. Admission rejection returns 429 with Retry-After. Retry the same reserve call and token to progress through the waiting room.
- Internal endpoints use `Authorization: Bearer <INTERNAL_TOKEN>`. GET `/internal/reservations/{id}?owner={userId}` checks a hold. POST to the same path with `/confirm` or `/release` before the query string returns the actual winning status, including when an opposite action already won. Default TTL is 120 seconds.
- Checkout requires a nonblank Idempotency-Key up to 128 characters per user. A matching replay returns the same order and current status. A changed reservation under the same key, reuse of a reservation with a new key, or checkout of a terminal hold returns 409. Missing key or invalid body returns 400. Order responses are `{"id":"<uuid>","status":"PENDING"}`. Poll GET /api/orders/{id} until CONFIRMED or FAILED. CONFIRMING and CANCELLING are intermediate states.
- Payment's service-only routes are POST `/internal/charges/{orderId}` and POST `/internal/charges/{orderId}/cancel`. The mock models a single charge per order. The brief supplies no amount, currency or payment method. PAYMENT_DELAY_MS defaults to 1000, FAILURE_PERCENT to 0 (100 forces failure), PAYMENT_TIMEOUT_SECONDS to 30.
- The brief specifies the signature but leaves callback fields open. This mock sends `{"order_id":"<uuid>","status":"SUCCEEDED"}` or FAILED. X-Signature is `t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>`. Never reserialize before checking. Bad or missing signature returns 401, malformed signed payload 400, unknown order 404, known order including duplicates 200. No independent timestamp cutoff is imposed. Only a pending order can accept a decision, subject to its database deadline.

## Local walkthrough

With setup enabled, use PowerShell against the local gateway. Poll the final request again if settlement is still pending.

```powershell
$base = 'http://127.0.0.1:8080/api'
$post = @{ Method = 'Post'; ContentType = 'application/json' }
$seed = Invoke-RestMethod "$base/eval/setup" @post -Body '{"store_id":"s","product_id":"p","stock":1,"users":1}'
$auth = @{ Authorization = "Bearer " + $seed.users[0].token }
$hold = Invoke-RestMethod "$base/cart/reserve" @post -Headers $auth -Body '{"store_id":"s","product_id":"p","qty":1}'
$auth['Idempotency-Key'] = [guid]::NewGuid().ToString()
$order = Invoke-RestMethod "$base/checkout" @post -Headers $auth -Body ($hold | ConvertTo-Json)
Invoke-RestMethod "$base/orders/$($order.id)" -Headers $auth
```
