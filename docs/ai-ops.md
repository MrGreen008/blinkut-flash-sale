# Read-only Blinkut MCP

The Python service uses the Model Context Protocol SDK's stateless Streamable HTTP transport at `http://127.0.0.1:8000/mcp`. The production HTTPS gateway forwards `/mcp` and `/ops/summary` to this service. Both routes require `Authorization: Bearer <MCP_TOKEN>` supplied privately in the environment. Generate a dedicated random token, share it privately with the competition evaluators, and rotate it after evaluation. There is no paid inference API. Prometheus, Loki and Grafana administration stay on loopback. The public routes are request-limited; absent or incorrect bearer tokens receive HTTP 401.

For a deployed VM use your actual public domain. The monitoring demonstration is a fixed ten-minute JSON RED summary; change `service` to one of catalog, inventory, checkout, payment or notification. It accepts neither custom PromQL nor log queries. The MCP client supports all five existing tools. From Windows PowerShell, set the token from a private prompt instead of typing it into shell history:

```powershell
$env:MCP_TOKEN = Read-Host 'Evaluator read-only token' -MaskInput
$base = 'https://sale.example.com'
$headers = @{ Authorization = "Bearer $env:MCP_TOKEN" }
Invoke-RestMethod "$base/ops/summary?service=checkout" -Headers $headers
python ops-mcp/client.py --url "$base/mcp" list
python ops-mcp/client.py --url "$base/mcp" get_consumer_lag '{"time_window_minutes":10}'
Remove-Item Env:MCP_TOKEN
```

The evaluator needs the HTTPS base URL and token only. Check an unauthenticated request to `/ops/summary` also returns 401. For local gateway verification, use `http://127.0.0.1:8080` as the base URL.

An MCP client supporting Streamable HTTP can configure the endpoint URL and bearer header. This repository also contains a Python standard-library protocol client that initializes the session, lists tools, and invokes a tool. Export MCP_TOKEN privately in your shell first.

```powershell
python ops-mcp/client.py list
python ops-mcp/client.py get_consumer_lag '{"time_window_minutes":10}'
python ops-mcp/client.py analyze_checkout_errors '{"start_time":"2026-12-21T13:32:14Z","end_time":"2026-12-21T13:33:44Z"}'
```

PowerShell may require escaping JSON quotes when passing them to a native command. The same tool can be called through an ordinary MCP client.

| Tool | Inputs | Output |
| --- | --- | --- |
| get_service_metrics | service, start_time, end_time | RED estimates, status distribution, p95 |
| search_service_logs | service, start_time, end_time, optional severity | up to 50 sanitized records |
| trace_correlation_id | correlation_id, start_time, end_time | up to 100 records across services |
| get_consumer_lag | time_window_minutes (1–120) | bounded time series of maximum fetch lag |
| analyze_checkout_errors | start_time, end_time | preceding equal-duration comparison, payment and inventory evidence, correlations, possible cause and uncertainty |

All timestamps must include an explicit timezone. Maximum requested window is two hours. Queries are constructed from whitelisted service names, severity levels, UUIDs and numeric durations. Clients cannot submit arbitrary PromQL/LogQL. The server imposes per-query timeouts, result limits and response-size limits. Unavailable data produces an understandable error or null estimate. It exposes structured operation, outcome, timestamp, correlation and identifier fields rather than raw log content, credentials, headers or bodies.

Example investigation: ask "Why did checkout errors spike at 20:03?" with the actual date and timezone, then use analyze_checkout_errors on a surrounding window. Allow room for a Prometheus scrape before and after the event. Prometheus increase is an estimate; compare with logs and actual terminal orders. No fixed 20:03 incident is fabricated.

Local observed failure incident on 2026-12-21 from 13:33:14 to 13:33:28 UTC (19:03:14–19:03:28 IST): five orders failed and all five units were restored. With a scrape margin of 60 seconds before and 15 seconds after, the actual MCP tool estimated 5.0709 failed payment decisions and compensations, returned the five distinct correlation IDs and identified payment failures. The prior comparison window had insufficient data because the stack had only just started. The trace tool retrieved checkout, payment, inventory and catalog records.

A second comparison used equal one-minute measured windows on 2026-12-21. Baseline 13:36:46–13:37:46 UTC (19:06:46–19:07:46 IST) had three confirmed orders. Failure window 13:37:46–13:38:46 UTC (19:07:46–19:08:46 IST) had three failed orders, with actual failing requests from 13:37:54 to 13:37:56 UTC. MCP calculated terminal failure fractions of 0.0 and 1.0, estimated 3.2727 failed decisions and compensations from scrapes, and reported the three actual correlation IDs. HTTP 5xx fraction was 0 in both windows because the mock decline is a business failure settled asynchronously. This is the measured incident evidence; the model must not assert that an incident occurred at 20:03 absent telemetry.
