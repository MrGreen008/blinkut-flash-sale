# Blinkut Flash Sale

Java 17 · Spring Boot 3 · PostgreSQL · Maven. [Competition brief](docs/requirements.md) · [Architecture](ARCHITECTURE.md) · [Plan](docs/plan.md) · [Evidence](docs/traceability.md) · [AI usage](docs/ai-usage.md) · [Slot 1 handoff](SLOT_1_HANDOFF.md).

## Local development

Run `mvn test` with Java 17+, Maven 3.9 and Docker Desktop or Docker Engine available. Testcontainers uses real PostgreSQL 17 and temporary secrets. Run `mvn package` for executable jars.

Copy `.env.example` to `.env`. Generate a different random value for every password, JWT_SECRET, INTERNAL_TOKEN and WEBHOOK_SECRET. Use at least 32 random bytes encoded as hex. Keep the file private. For competition deployment only, supply the required webhook value from the brief through the environment. Set EVAL_ENABLED=true only in an isolated evaluator environment.

Run `docker compose up --build`. The public API is at http://localhost:8080. Services expose `/actuator/health`, `/actuator/prometheus` and `/v3/api-docs` directly on localhost. Add `--profile backbone` before `up` to also start Redis and Redpanda. They have no clients in Slot 1. PostgreSQL initializes roles and databases on first volume creation only.

| Module | Local port | Responsibility |
| --- | --- | --- |
| catalog | 8081 | Local product projection, initially empty |
| inventory | 8082 | Evaluator setup, stock, reservations and TTL |
| checkout | 8083 | Orders, payment callbacks and saga recovery |
| payment | 8084 | Mock charges and webhook delivery |
| notification | 8085 | Worker skeleton and processed-event table |

For standalone startup use `java -jar inventory/target/inventory-1.0-SNAPSHOT-exec.jar` or another module's executable. Export DB_URL (JDBC), DB_USER, DB_PASSWORD and that service's environment entries from compose.yaml. Use a separate empty PostgreSQL database for each app. Internal URLs default to localhost. Flyway runs at startup.

## Wire assumptions

The [brief](docs/requirements.md) fixes field names and selected HTTP outcomes. These additional choices make the examples executable.

- JSON over HTTP. Successful evaluator calls return 200. IDs for store and product are nonblank strings up to 128 characters. Generated users, reservations and orders use UUIDs. Users is an integer count from 1 to 100000. Stock and quantity are integers.
- Setup is unauthenticated behind the flag, returns 404 when disabled and rejects resets with active holds (409). Tokens last one hour. Send `Authorization: Bearer <token>` for catalog, reserve, checkout and order reads. Missing or invalid credentials return 401. Another buyer's resource returns 404.
- Catalog returns an array of `{product_id,available}`. Reserve takes a positive qty and returns only reservation_id. Missing stock and insufficient stock both return 409. Optional Idempotency-Key on reserve allows safe retries. Without it every reserve is a new intent. No load shedding in this slot, so 429 with Retry-After is pending.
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
