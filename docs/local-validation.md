# Slot 2 local evidence

These tests ran on the Windows development machine with Docker Desktop (Java 17 application images). The host Maven toolchain used JDK 21 with Java release 17. This is local correctness and smoke evidence, and does not establish performance at the competition's deployment target.

## Checkpoints

- Slot 1 independently rerun before commit f17e35b: 17 tests passed, no failures, errors or skips.
- Outbox checkpoint: 7 selected tests passed (EventPublisherTest and InventoryHttpTest). Kafka-compatible Redpanda, durable retry, committed-only publication and ordered versions verified.
- Catalog checkpoint: one integration test passed, including duplicate and stale snapshot handling, consumer restart and a fresh-group rebuild.
- Cache checkpoint: two integration tests passed, including paused Redis and a deliberately late stale-key write.
- Admission checkpoint: 7 selected tests passed, including FIFO, caps and 429 with Retry-After.
- Notification checkpoint: one Redpanda integration test passed, including restart and duplicate delivery.
- Java telemetry checkpoint: 15 selected tests passed with correlated failed payment and actual Prometheus metrics.
- MCP checkpoint: five Python tests passed. SDK dependency pins were required after an incompatible Pydantic release failed import. All five MCP tools invoked successfully from an authenticated protocol client and a missing token returned 401.

- Final Maven clean verify: **24 passed, 0 failures, 0 errors, 0 skipped**, in 4 min 2 s. All original 17 and seven added tests ran. The prior full run exposed a remapped Testcontainers broker port on direct restart and Redis auto-health on the shared test classpath. The corrected suite passed and the actual Compose broker restart independently passed.
- Final Python unittest discovery: **5 passed**.
- Rebuilt full Compose stack: all five application healthchecks plus MCP, Redis and PostgreSQL healthy. Gateway purchase, projection, notification, Prometheus and MCP discovery verified. The MCP healthcheck required IPv4 loopback because localhost resolved to IPv6.

## Actual local Compose verification

- All five Java 17 images built, all five Actuator health endpoints returned UP, and all five Prometheus targets were UP.
- Gateway evaluator setup, reserve, duplicate checkout and order read returned the same confirmed order ID. Stock projection changed 1→0; a competing request returned 409. Notification records were populated.
- Grafana provisioned 16 panels and returned collected checkout metrics through its actual datasource. Queries for 15 panels had data at the initial incident timestamp. HTTP 5xx had no samples because no HTTP 5xx occurred; the dashboard now explicitly displays zero using the total-request series. Retesting via Grafana returned five series for the corrected 5xx panel.
- Loki returned the successful order's real correlation across inventory, checkout and payment. MCP later traced checkout, payment, inventory and catalog for a failed flow.
- With Redpanda stopped, two inventory changes committed and both outbox rows stayed unpublished. The catalog still served availability 3. After restarting the same broker, all three aggregate versions were marked published and catalog reached availability 1. Pausing inventory then left catalog reads functional. Notification database contained 9 confirmed and 8 failed records from the local demonstrations.
- MCP returned a safe tool error while Loki was stopped. Loki was restarted afterward. The two real payment incidents are recorded in [AI ops](ai-ops.md).

## k6 smoke runs

Executed `grafana/k6:1.2.3` on the isolated Compose network with `BASE_URL=http://gateway` and the six modes in [load/flash.js](../load/flash.js). All thresholds passed with 0 unexpected errors, and every non-health run had an authoritative zero-difference SQL audit.

| Scenario | VUs | Duration setting | HTTP req/s incl. setup | p95 (ms) | 200 | 409 | 429 |
| --- | ---: | --- | ---: | ---: | ---: | ---: | ---: |
| Health | 1 | 3s | 21.15 | 10.93 | 65 | 0 | 0 |
| Catalog | 5 | 4s | 77.55 | 16.56 | 334 | 0 | 0 |
| Reservations | 16 | 5s | 247.73 | 26.29 | 8 | 1251 | 0 |
| Workflow | 3 | 5s | 27.43 | 14.67 | 30 | 112 | 0 |
| Sudden spike | 20 max | 4s plateau | 177.09 | 27.49 | 10 | 1773 | 0 |
| Shedding | 12 | 5s | 12.39 | 169.66 | 9 | 0 | 60 |

Status counters reflect measured scenario requests, excluding setup/catalog polling before the scenario. The HTTP throughput and p95 include those HTTP setup calls. Workflow produced five confirmed orders. Shed used per-product limit 2/s and queue caps 4/product and 16 global. Default configuration was restored afterward.

| Allocation | Seeded | Available | Active | Confirmed | Difference | Oversold |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Catalog | 5 | 5 | 0 | 0 | 0 | 0 |
| Reserve | 8 | 0 | 8 | 0 | 0 | 0 |
| Workflow | 5 | 0 | 0 | 5 | 0 | 0 |
| Spike | 10 | 0 | 10 | 0 | 0 | 0 |
| Shed | 30 | 21 | 9 | 0 | 0 | 0 |

The active units were outstanding holds at audit time, not sales. SQL derives confirmed units from post-seed outbox versions and the reservation quantity. Expired or released reservations return to available stock. Follow [load/README.md](../load/README.md) for exact reproduction and Slot 3 live testing.

## Slot 3 final local verification

- The existing `feature/slot-3-hardening` remote branch was fast-forwarded to merged dev commit `c145df7`. GitHub Actions Verify completed successfully for the Slot 2 PR (run 50869905196) and dev merge (run 50869944973). GitHub reports public visibility.
- `mvn -B clean verify` using cached Maven 3.9.11 targeting Java 17, Docker Desktop Engine 29.9.3 and real Testcontainers dependencies succeeded in **3 min 22 s**. All **24 tests passed**, 0 failures, 0 errors, 0 skipped (1 common, 1 inventory, 2 checkout, 20 integration). No application-code changes were made. The integration suite covers the PostgreSQL stock contention and expiry race, saga recovery, raw-body signatures, consumer duplicate/stale events, broker outage and cache/admission failure handling. The 100-way contention test asserts 17 successful reservations and 83 sold-out responses for 17 units.
- `python -m unittest discover -s ops-mcp -v` passed **5/5** tests.
- `docker compose --env-file .env.slot3 -f compose.yaml -f compose.prod.yaml config --quiet` succeeded with privately generated local secrets. The resolved model has 15 services (14 long-running containers plus the topic initializer), memory limits on all services, restart policies on all long-running services, bounded JSON logs and healthchecks for the Java services, gateway, PostgreSQL, Redis, Redpanda and MCP. Only gateway (8080), Grafana (3000), Prometheus (9090), Loki (3100) and MCP (8000) have host port bindings, each on 127.0.0.1. PostgreSQL and Redpanda use named persistent volumes. Telemetry readiness is checked through its private endpoints.
- Production Compose rebuilt all five Java images. The MCP rebuild failed on a PyPI `cryptography` wheel download read timeout. Its previously verified Slot 2 image was compared to the current `server.py`, `telemetry.py` and `requirements.txt` line by line (case-sensitive, ignoring newline representation) and reused locally. Fresh MCP image build on the deployment remains to be verified. `up -d --no-build --wait --wait-timeout 180` succeeded. All 14 long-running containers were up, the topic job exited 0, all five public health routes returned UP, and the demo and three OpenAPI routes returned HTTP 200.
- All five Prometheus targets were UP, Grafana `/api/health` returned 200, and Loki `/ready` initially returned 503 before returning 200 on recheck. MCP health returned 200, unauthenticated requests returned 401, authenticated discovery listed all five tools, and `get_consumer_lag` succeeded. The initial PowerShell smoke polling harness timed out despite the database projection being seeded correctly. A standard-library HTTP client successfully completed the purchase and chaos checks below.
- An actual post-recovery `docker stats --no-stream` sample showed approximately 2.0 GiB of combined container memory on Docker Desktop (12 CPUs exposed, about 7.6 GiB RAM). This was light local traffic. The VM recommendation accounts for the configured limits and host/build headroom.

### Local consumer termination and recovery (G1)

Executed on the isolated Slot 3 production Compose stack with `COMPOSE_PROJECT_NAME=blinkut-slot3` and generated test keys. Test store `slot3-chaos-79612736`, product `festival`, seeded stock 4, users 4. Waited for catalog to report 4, reserved one unit, then killed the live catalog process before checkout. Catalog exited with code 137. While catalog remained unavailable, checkout confirmed order `fc398749-7ee8-4a9f-b0a7-283de04977d0` and a duplicate checkout returned the same ID. Three additional buyers each reserved one unit; a further reserve received HTTP 409. The catalog consumer group had lag 4. Started catalog and observed projection availability 0, matching inventory; the same group reached lag 0. Notification database contained one terminal-order record.

Reproduction on a fresh isolated test store is the [purchase walkthrough](../README.md#local-walkthrough) with stock 4 and users 4. Execute the first reserve, then use the following commands before checkout. Complete checkout for the first hold, make three more reservations using the remaining tokens, and observe the sold-out response. Substitute the actual environment file when running.

```powershell
$dc = @('compose','--env-file','.env.slot3','-f','compose.yaml','-f','compose.prod.yaml')
docker @dc kill -s SIGKILL catalog
docker @dc ps -a catalog
# While catalog is stopped, complete checkout and reserve the remaining stock.
docker @dc exec -T redpanda rpk group describe blinkut-catalog-v1 -X brokers=redpanda:9092
Get-Content -Raw load/audit.sql | docker @dc exec -T postgres psql -U postgres -d inventory -v store_id='<test-store>'
docker @dc start catalog
# Poll the public catalog until it matches the inventory audit.
docker @dc exec -T redpanda rpk group describe blinkut-catalog-v1 -X brokers=redpanda:9092
```

Observed before and after hold expiry:

| Seeded | Available | Active | Confirmed | Difference | Oversold |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 4 | 0 | 3 | 1 | 0 | 0 |
| 4 | 3 | 0 | 1 | 0 | 0 |

The second row was measured again after TTL expiry. The broker group lag went 4 → 0, and recovered projection version was 6 before TTL and 9 afterward, with availability 3. An authenticated MCP `trace_correlation_id` invocation for `52eeae96-7563-4166-a593-64fef85e7fac` returned catalog, inventory, checkout and payment records, including the successful signed webhook and CONFIRMED transition. This demonstrates consumer outage recovery on real Redpanda and PostgreSQL. It is local functional evidence; it does not measure deployment throughput.

### Public deployment and M6

Pending. The user confirmed an authorized VM is unavailable. No public URL, live load traffic, live latency or throughput, or production availability measurements exist. The Slot 2 k6 table above remains local evidence. Use the [OCI VM setup](../README.md#oracle-cloud-always-free-deployment) and [deployed test runbook](../load/README.md#public-deployment-runbook-pending-authorized-vm) once the VM and DNS are arranged.

## Final OCI patch verification

- GitHub Actions run 50873678462 failed while resolving Spring Boot 3.5.8 from Maven Central (HTTP 429 reported). Application dependency versions were retained. The patched feature-branch push triggers a new Verify workflow.
- `docker buildx imagetools inspect` confirmed ARM64 descriptors for PostgreSQL 17 Alpine, Redis 8 Alpine, Redpanda v24.3.9, Maven 3.9.11 Temurin 17, Nginx Alpine, Prometheus 3.5.0, Grafana 12.1.0, Loki 3.5.3, Alloy 1.10.0 and Python 3.12 Alpine. `eclipse-temurin:17-jre-alpine` exposed only amd64; `17-jre-noble` exposed amd64 and ARM64 and was selected. The local amd64 Noble runtime returned Java 17.0.21.1 and `/usr/bin/wget`, preserving healthcheck compatibility. ARM64 Python wheels for Pydantic core 2.33.2 and the observed Cryptography 51.0.1 were confirmed on PyPI. Native ARM deployment remains untested.
- Complete `mvn -B clean verify` executed once in 3 min 54 s: all 24 existing tests passed, and the new DLQ test errored because its polling query expected a row before one existed. After correcting only the test query, `mvn -B -pl integration-tests -am -Dtest=DeadLetterReplayTest -Dsurefire.failIfNoSpecifiedTests=false test` passed (1 test, 0 failures/errors/skips, 1 min 24 s). This gives 25 passing tests across the full run and the targeted retry. The test captured the invalid inventory snapshot after three attempts at partition 2 offset 1, held the following version behind it, applied a reviewed replacement at the original offset and verified monotonic projection, offset advancement and duplicate replay.
- `python -m unittest discover -s ops-mcp -v` passed 6/6, including the fixed ten-minute monitoring window. Fresh MCP dependency installation using a persistent pip download cache and increased timeout failed at the PyPI index with `No matching distribution found for pydantic==2.11.9`. That version is available and the unchanged seven direct pins were verified in the cached local image. To test the newly changed application code locally, an offline image layer copied the new `server.py` and `telemetry.py` over the verified dependencies. Fresh dependency installation on OCI remains pending.
- All five Java images rebuilt using the Noble runtime. The patched production stack started with the existing isolated PostgreSQL and Redpanda volumes and new Flyway migrations. All five public health routes were UP, gateway checkout reached CONFIRMED and the catalog projected availability 0. Through the local Nginx gateway, missing/wrong bearer tokens on `/mcp` and `/ops/summary` each returned 401; a valid token with an invalid service returned 400, and Prometheus/Grafana internal paths returned 404. A valid bearer token returned the fixed-window RED summary, discovered all five MCP tools and successfully invoked `get_consumer_lag`. After eight spaced catalog reads, the authenticated summary reported a 10-minute scrape-based estimate of 8.6265 requests, 0.0144 requests/s, p95 0.2467 seconds and zero estimated 5xx. These sparse local observation values demonstrate the monitoring route; they are not load-test measurements. HTTPS and native ARM64 remain VM checks.
