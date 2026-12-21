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
