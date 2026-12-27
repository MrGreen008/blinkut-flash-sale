# Blinkut Flash Sale

Java 17 · Spring Boot 3 · PostgreSQL · Maven. [Competition brief](docs/requirements.md) · [Architecture](ARCHITECTURE.md) · [Feature status and evidence](docs/traceability.md) · [AI usage log](docs/ai-usage.md).

[Live application](https://blinkut-flash-sale.duckdns.org/) · [AI Ops console](https://blinkut-flash-sale.duckdns.org/ai-ops) · OpenAPI for [Catalog](https://blinkut-flash-sale.duckdns.org/docs/catalog), [Inventory](https://blinkut-flash-sale.duckdns.org/docs/inventory) and [Checkout](https://blinkut-flash-sale.duckdns.org/docs/checkout).

Blinkut implements a festival-sale backend with expiring stock holds, a durable checkout saga, an independently readable catalog and operational telemetry. Five Spring Boot services communicate by authenticated HTTP and Redpanda events. See the [technical walkthrough](WALKTHROUGH_GUIDE.md) for the purchase lifecycle and interview preparation.

M1–M5 and M7 have local verification evidence, as do G1 (consumer recovery) and G2 (owner-local dead-letter quarantine and controlled replay). Initial deployed k6 runs are recorded alongside the local tests. M6 evidence is partial because the authoritative production stock-conservation audit has not been recorded. See the [measured production results and limits](docs/traceability.md#public-deployment-evidence).

AI assistance covered implementation, targeted review, local verification and documentation. The [AI usage log](docs/ai-usage.md) records the work and its verification per checkpoint. Kubernetes, nearest-store fulfillment and restock suggestions are outside the implemented release scope.

## Local development

Run `mvn clean verify` with Java 17+, Maven 3.9 and Docker Desktop or Docker Engine available. Testcontainers uses real PostgreSQL 17, Redpanda, Redis and temporary secrets. Run `python -m unittest discover -s ops-mcp -v` for the AI ops unit tests.

Copy [`.env.example`](.env.example) to `.env`. Populate `POSTGRES_PASSWORD`, `CATALOG_PASSWORD`, `INVENTORY_PASSWORD`, `CHECKOUT_PASSWORD`, `PAYMENT_PASSWORD`, `NOTIFICATION_PASSWORD`, `GRAFANA_ADMIN_PASSWORD`, `JWT_SECRET`, `INTERNAL_TOKEN`, `WEBHOOK_SECRET` and `MCP_TOKEN`. Use distinct random values of at least 32 bytes encoded as hex for local testing. For the competition deployment, set `WEBHOOK_SECRET` privately to the value prescribed in the brief. Keep `.env` private and enable `EVAL_ENABLED=true` only in an isolated evaluator environment.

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

## Oracle Cloud Always Free deployment

The [production application](https://blinkut-flash-sale.duckdns.org/) is deployed on Oracle Cloud at application revision `b079ca3474db73d333520b879bbe4c3b1dfdd997`, as reported by the operator. Read-only submission checks reached the homepage, AI Ops console, all five service health endpoints and all three OpenAPI documents. The competition requires continued availability through January 31, 2027. These checks establish current availability.

The steps below are a reference installation for a fresh Ampere A1 host. For that profile, select an eligible Ubuntu 24.04 LTS **aarch64** image, a public subnet and IPv4 address, and an SSH public key. Check regional capacity, tenancy quotas and instance eligibility before provisioning. Keep backups and monitor the existing VM throughout the required availability window. [OCI Free Tier](https://docs.oracle.com/en-us/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm) · [Platform images](https://docs.oracle.com/en-us/iaas/Content/Compute/References/images.htm).

From Windows PowerShell, create a key if needed, upload only its `.pub` file to OCI at provisioning, then connect. Substitute your actual public IP and key path.

```powershell
ssh-keygen -t ed25519 -f "$env:USERPROFILE\.ssh\blinkut-oci"
ssh -i "$env:USERPROFILE\.ssh\blinkut-oci" ubuntu@VM_PUBLIC_IP
```

The Compose runtime memory limit totals approximately 6.2 GiB including the topic initializer. Redis is capped at 128 MB data and Redpanda uses one core. Keep current admission and JVM limits initially, build with limited parallelism on 2 OCPUs, and measure before tuning. The previous light local stack consumed around 2 GiB; that sample is from x86 Docker Desktop. Native ARM performance remains unmeasured.

Registry manifest inspection confirmed native `linux/arm64` for these exact tags:

| Image | Tag |
| --- | --- |
| PostgreSQL | `postgres:17-alpine` |
| Redis | `redis:8-alpine` |
| Redpanda and initializer | `docker.redpanda.com/redpandadata/redpanda:v24.3.9` |
| Java build | `maven:3.9.11-eclipse-temurin-17` |
| Java runtime | `eclipse-temurin:17-jre-noble` (replaces the amd64-only `17-jre-alpine`) |
| Gateway | `nginx:alpine` |
| Metrics | `prom/prometheus:v3.5.0` |
| Dashboards | `grafana/grafana:12.1.0` |
| Logs and collector | `grafana/loki:3.5.3`, `grafana/alloy:v1.10.0` |
| MCP base | `python:3.12-alpine` |

PyPI publishes a CPython 3.12 musllinux ARM64 wheel for `pydantic-core==2.33.2` and compatible ABI3 ARM64 musllinux wheels for `cryptography==51.0.1`, the native dependencies seen during the local build attempts. [Pydantic core wheels](https://pypi.org/project/pydantic-core/2.33.2/#files) · [Cryptography wheels](https://pypi.org/project/cryptography/51.0.1/#files). The full ARM Python dependency installation and native execution still need verification on the VM. Use native image selection without a `linux/amd64` override.

Install Docker Engine from its Ubuntu repository and a host Caddy reverse proxy. On a fresh authorized VM:

```sh
sudo apt-get update
sudo apt-get install -y ca-certificates curl git openssl caddy
uname -m
dpkg --print-architecture
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo "$VERSION_CODENAME") stable" | sudo tee /etc/apt/sources.list.d/docker.list >/dev/null
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo systemctl enable --now docker
sudo docker compose version
sudo docker info --format '{{.Architecture}}'
git clone --branch main https://github.com/MrGreen008/blinkut-flash-sale.git
cd blinkut-flash-sale
umask 077
cp .env.example .env
for key in POSTGRES_PASSWORD CATALOG_PASSWORD INVENTORY_PASSWORD CHECKOUT_PASSWORD PAYMENT_PASSWORD NOTIFICATION_PASSWORD JWT_SECRET INTERNAL_TOKEN GRAFANA_ADMIN_PASSWORD MCP_TOKEN; do
  sed -i "s/^$key=$/$key=$(openssl rand -hex 32)/" .env
done
sed -i 's/^EVAL_ENABLED=false$/EVAL_ENABLED=true/' .env
chmod 600 .env
nano .env
```

In the editor supply the exact private competition `WEBHOOK_SECRET` value (use Compose dotenv quoting if necessary). Set `FAILURE_PERCENT=0` for live baseline tests. All other required secrets were generated above. Keep the isolated evaluator environment dedicated to competition data, since the enabled setup hook can create users and reseed stock. See [Docker install guidance](https://docs.docker.com/engine/install/ubuntu/) and [Caddy HTTPS requirements](https://caddyserver.com/docs/automatic-https).

Confirm `aarch64` / `arm64` in the architecture checks. With Compose v2.24+:

```sh
sudo docker compose -f compose.yaml -f compose.prod.yaml config --quiet
sudo docker compose --parallel 1 -f compose.yaml -f compose.prod.yaml build
sudo docker compose -f compose.yaml -f compose.prod.yaml up -d --no-build --wait --wait-timeout 300
sudo docker compose -f compose.yaml -f compose.prod.yaml ps -a
sudo docker stats --no-stream
curl --fail --retry 20 --retry-delay 2 http://127.0.0.1:3100/ready
curl --fail http://127.0.0.1:9090/-/ready
curl --fail http://127.0.0.1:3000/api/health
curl --fail http://127.0.0.1:8000/health
sudo docker compose -f compose.yaml -f compose.prod.yaml images
```

The MCP build keeps its pinned dependencies, retries downloads, and caches them across build attempts. If PyPI or Maven Central returns a transient dependency error, retry the failed service build once the registry is reachable. For example, `sudo docker compose --parallel 1 -f compose.yaml -f compose.prod.yaml build mcp`. The local final patch encountered a PyPI index failure; see [verification details](docs/local-validation.md#final-oci-patch-verification).

Point the domain's DNS A record to the VM public IPv4. Add an AAAA record only if IPv6 is configured end to end. In the OCI subnet security list or network security group allow stateful ingress TCP 80/443 from `0.0.0.0/0`, TCP 22 from your administrative public IP `/32` only, and outbound DNS/HTTPS. Remove broader SSH ingress if present. For the OCI Ubuntu image's host iptables firewall, inspect `sudo iptables -L INPUT -n --line-numbers`; if restrictive rules are present, allow web ports before the reject rule and persist them:

```sh
sudo iptables -I INPUT 1 -p tcp -m multiport --dports 80,443 -j ACCEPT
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y iptables-persistent
sudo netfilter-persistent save
```

The production override removes direct application ports and retains gateway, Grafana, Prometheus, Loki and MCP ports on loopback. Database, Redis and broker have no host port bindings.

Replace `sale.example.com` below with the actual DNS name, then run:

```sh
sudo tee /etc/caddy/Caddyfile >/dev/null <<'EOF'
sale.example.com {
    reverse_proxy 127.0.0.1:8080
}
EOF
sudo caddy validate --config /etc/caddy/Caddyfile
sudo systemctl enable --now caddy
sudo systemctl reload caddy
curl --fail https://sale.example.com/
for service in catalog inventory checkout payment notification; do
  curl --fail "https://sale.example.com/health/$service"
done
for service in catalog inventory checkout; do
  curl --fail "https://sale.example.com/docs/$service" -o /dev/null
done
```

From a separate client check the demo, HTTPS certificate, API purchase flow and [live k6 runbook](load/README.md). Evaluators connect using HTTPS `https://sale.example.com/mcp` (Streamable HTTP) with `Authorization: Bearer <MCP_TOKEN>`, shared privately as a dedicated read-only credential. The authenticated JSON monitoring view at `https://sale.example.com/ops/summary?service=checkout` provides the recent ten-minute RED report. No SSH account or Grafana admin password is required. Available services and example requests are in [AI ops](docs/ai-ops.md). Operators access private Grafana and telemetry over SSH:

```sh
ssh -N -L 3000:127.0.0.1:3000 -L 9090:127.0.0.1:9090 -L 3100:127.0.0.1:3100 -L 8000:127.0.0.1:8000 ubuntu@VM_HOST
```

Grafana requires its generated password. MCP and the public monitoring view enforce bearer authorization at the MCP server, bounded queries and gateway request limits. Alloy has trusted Docker socket access for logs. A read-only socket mount still permits Docker API operations, so keep Alloy private.

The database and broker have named persistent volumes. Docker restart policies restore long-running containers after restart, and the production override bounds container JSON logs. Prometheus and Loki retain seven days of telemetry. Monitor `df -h`, `sudo docker system df`, `sudo docker stats --no-stream` and consumer lag. Event retention is unlimited by time. Take encrypted off-host database backups (e.g. `sudo docker compose exec -T postgres pg_dumpall > backup.sql` under `umask 077`) and coordinated broker volume snapshots using the host backup mechanism. Test restoration before relying on backups. Keep the restricted `.env` and TLS state secure alongside the recovery plan. Avoid `docker compose down -v` on the deployment. Verify the service, VM billing duration and uptime through the required date.

## Public API

| Method and path | Authentication |
| --- | --- |
| GET `/api/stores/{storeId}/products` | Buyer JWT |
| POST `/api/eval/setup` | Environment-gated evaluator hook |
| POST `/api/cart/reserve` | Buyer JWT |
| POST `/api/checkout` | Buyer JWT and Idempotency-Key |
| POST `/api/payments/webhook` | X-Signature HMAC |
| GET `/api/orders/{id}` | Buyer JWT |

The flash sale UI uses evaluator-issued buyer tokens. Open `/` and use **Evaluator setup** to seed a test allocation when setup is enabled, or paste an existing buyer token. Alternatively, use `POST /api/eval/setup` as shown in the [local walkthrough](#local-walkthrough) and send the returned buyer JWT as a bearer credential for catalog, reservation, checkout and order requests. The UI keeps it in page memory. Inventory verifies projected availability at reservation time.

The [AI Ops console](https://blinkut-flash-sale.duckdns.org/ai-ops) uses a separate, privately issued MCP bearer token for `/mcp` and `/ops/summary`. A buyer JWT is for purchase requests. Evaluators obtain MCP credentials from the operator and can use the browser console or an MCP-compatible client. See [authentication, parameters and examples](docs/ai-ops.md).

| MCP tool | Function |
| --- | --- |
| `get_service_metrics` | Service request, error and duration metrics |
| `search_service_logs` | Bounded search over sanitized service logs |
| `trace_correlation_id` | Correlated log records across services |
| `get_consumer_lag` | Maximum consumer fetch lag over a bounded window |
| `analyze_checkout_errors` | Checkout incident window versus preceding baseline, with supporting evidence |

The gateway serves pinned Bootstrap 5.3.9 assets from the repository, so the UI needs no frontend build or runtime CDN. See the [frontend verification and gateway rollout steps](docs/ui-verification.md).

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
