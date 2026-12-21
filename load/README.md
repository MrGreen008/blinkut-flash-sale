# Reproducible k6 tests

Start the local stack with EVAL_ENABLED=true and the mock configured for success. Run k6 against the gateway. Use an isolated store per run (the script chooses one unless overridden).

```powershell
k6 run -e BASE_URL=http://localhost:8080 -e MODE=health -e VUS=1 -e DURATION=5s load/flash.js
k6 run -e MODE=catalog -e VUS=20 -e DURATION=15s load/flash.js
k6 run -e MODE=reserve -e VUS=50 -e STOCK=20 -e DURATION=15s load/flash.js
k6 run -e MODE=workflow -e VUS=10 -e STOCK=20 -e DURATION=15s load/flash.js
k6 run -e MODE=spike -e VUS=100 -e STOCK=50 -e DURATION=15s load/flash.js
k6 run -e MODE=shed -e VUS=50 -e STOCK=100 -e DURATION=15s load/flash.js
```

To force admission rejection in a controlled local run, configure RESERVE_PRODUCT_RPS=2, WAITING_PRODUCT_CAP=4 and WAITING_GLOBAL_CAP=16 and recreate only inventory before the shed mode. Restore settings afterward. Keep the total duration including graceful stop shorter than reservation TTL for a pure reserve-only test if comparing successful requests directly with seeded stock. Otherwise use the conservation audit below.

The script reports status counters separately for 200, expected 409 sold out, expected 429 admission rejection and other errors. RED throughput, error checks and p95 are k6 metrics. Workflow polls boundedly for terminal orders and reports confirmed and failed counts. A missing terminal status fails a check and is not counted as confirmed.

## Authoritative inventory audit

Each run prints its store_id, product_id and seeded quantity. Immediately after the run, use the same local database owned by inventory. Set the store variable to the exact printed ID. In Windows PowerShell:

```powershell
Get-Content -Raw load/audit.sql | docker compose exec -T postgres psql -U postgres -d inventory -v store_id='<printed-id>'
```

The stock_conservation view groups the latest allocation, available units, active holds and confirmed quantity since the latest seed. Released and expired holds restore units to available stock. A consistent allocation has difference=0 and oversold_units=0. Historical allocations are excluded by the latest seed version. A 200 response alone is not evidence of a sale or of conservation. Keep audit output with the k6 report. Local figures are correctness/smoke evidence. Repeat on the actual deployment in Slot 3.

With Docker k6, run on the Compose network and use BASE_URL=http://gateway, mounting only the load directory at /scripts. The evaluator hooks and issued tokens are used unchanged.
