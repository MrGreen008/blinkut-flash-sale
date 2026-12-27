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

<a id="public-deployment-runbook-pending-authorized-vm"></a>

## Public deployment runbook

Run from a separate client with k6 installed to avoid competing with the server for CPU. Substitute the authorized HTTPS domain. Confirm that all five health routes are UP and the manual purchase in README settles to CONFIRMED first. Use distinct stores (the default IDs are timestamped). Start at the small settings below. If thresholds, health, latency or conservation deteriorate, stop and investigate before escalating.

```sh
mkdir -p results
BASE_URL=https://sale.example.com
k6 run -e BASE_URL="$BASE_URL" -e MODE=health -e VUS=1 -e DURATION=5s --summary-export=results/health.json load/flash.js 2>&1 | tee results/health.log
k6 run -e BASE_URL="$BASE_URL" -e MODE=workflow -e VUS=3 -e STOCK=5 -e DURATION=10s --summary-export=results/workflow.json load/flash.js 2>&1 | tee results/workflow.log
k6 run -e BASE_URL="$BASE_URL" -e MODE=reserve -e VUS=16 -e STOCK=8 -e DURATION=10s --summary-export=results/reserve.json load/flash.js 2>&1 | tee results/reserve.log
k6 run -e BASE_URL="$BASE_URL" -e MODE=catalog -e VUS=20 -e STOCK=5 -e DURATION=15s --summary-export=results/catalog.json load/flash.js 2>&1 | tee results/catalog.log
k6 run -e BASE_URL="$BASE_URL" -e MODE=spike -e VUS=20 -e STOCK=10 -e DURATION=5s --summary-export=results/spike.json load/flash.js 2>&1 | tee results/spike.log
```

Use Bash with `set -o pipefail` so a failed k6 process is visible through `tee`. For increasing traffic, repeat catalog and spike at 50 then 100 VUs only while the previous stage is healthy. Record exact durations, VUs and stock. On the server, run an audit for each printed store ID immediately and again after any outstanding holds expire:

```sh
sudo docker compose -f compose.yaml -f compose.prod.yaml exec -T postgres psql -U postgres -d inventory -v store_id='<printed-id>' < load/audit.sql
sudo docker stats --no-stream
lscpu
free -h
df -h
```

Record request total/rate, p95, expected 409 and 429, unexpected errors, successful reservations, confirmed/failed orders, test runtime, server specs and authoritative seeded/available/active/confirmed/difference/oversold values. In workflow mode verify at least one order confirmed and inspect any failed or unsettled order. A pure reserve-only run can show outstanding holds before TTL returns them to the available pool. [Initial deployed measurements](../docs/traceability.md#public-deployment-evidence) are recorded. M6 remains partial until the production stock-conservation audit is recorded.
