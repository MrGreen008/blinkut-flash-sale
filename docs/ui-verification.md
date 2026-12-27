# Frontend verification and rollout

## Root cause and repair

Chrome against `http://localhost:8080` reproduced HTTP 404 for `/theme.js` and `/ai-ops`. The moon button was present in the mounted HTML, but the failed script request left it without a click handler. The console HTML and JavaScript were already on the host and inside the container. The running Nginx workers still used the older routes. `nginx -T` read the updated configuration from the bind mount, while HTTP requests continued to use the worker configuration loaded at startup. Reloading Nginx changed both routes and `/ops.js` to HTTP 200 without changing JavaScript, CSS, Bootstrap or the browser cache.

The final gateway was recreated from the same local Compose project to load the completed configuration. Exact static routes serve both console URL forms and revalidate mutable frontend assets with `Cache-Control: no-cache`. The versioned Bootstrap files keep their immutable policy. The allowlisted API reference reads the existing OpenAPI specs, while the console uses the authenticated MCP transport and the authenticated ten-minute service summary.

## Local startup and acceptance

The verified local gateway is [localhost:8080](http://localhost:8080/). From the repository root on this workstation:

```powershell
$compose = @('-p','blinkut-slot3','--env-file','.env.slot3','-f','compose.yaml','-f','compose.prod.yaml')
docker context show
docker compose @compose config --quiet
docker compose @compose up -d --no-deps --no-build --pull never --force-recreate --wait gateway
docker compose @compose exec gateway nginx -t
```

The command above refreshes the gateway in the existing running project. On a stopped project, start the required services with `docker compose @compose up -d` first. Use the existing local environment, with evaluator setup enabled only for isolated fixtures. Both the dashboard and [AI Ops console](http://localhost:8080/ai-ops) use the same theme preference.

To use AI Ops, paste the separately issued local MCP token into the masked field and select **Connect**. The console authenticates, discovers the available tools and loads the recent service summary. The credential stays in page memory and is cleared on disconnect or navigation. **Show** only reveals what is currently typed. Use **Analyse checkout errors** with a real incident window, or copy a dashboard correlation ID to trace its service logs. An empty or unavailable sample is identified in the results.

The regression script uses Chrome and Playwright Core. If Playwright Core is unavailable, install it outside the repository and point the script to it:

```powershell
npm install --prefix "$env:TEMP/blinkut-ui-browser" --no-audit --no-fund --no-package-lock playwright-core@1.57.0
$env:PLAYWRIGHT_MODULE = Join-Path $env:TEMP 'blinkut-ui-browser/node_modules/playwright-core'
```

Obtain the local test credential in memory without printing it or placing it in shell history:

```powershell
$env:MCP_TOKEN = docker compose @compose exec -T mcp printenv MCP_TOKEN
try { node tests/ui.acceptance.cjs } finally { Remove-Item Env:MCP_TOKEN -ErrorAction SilentlyContinue }
```

The checks create a fresh local evaluator store. The health check advances a controlled browser clock by exactly 300,000 ms. The MCP, catalog, checkout and OpenAPI requests go to the actual local services.

### Browser acceptance results

All 25 checks passed in Chrome against the running `blinkut-slot3` stack on port 8080.

| Checks | Result | Observed |
| --- | --- | --- |
| 1–4 | PASS | Light first visit, keyboard-accessible theme toggle on a URL with a query and fragment, computed body/card/nav colors, dark persistence and return to light. |
| 5–10 | PASS | Both console links, both route forms, cache-bypassing reload, Back to Blinkut and logo navigation, and successful JavaScript and CSS requests. The original GitHub guide returned HTTP 200. |
| 11–13 | PASS | Absent and invalid credentials returned HTTP 401. Valid credentials loaded the service summary and discovered the tools. Real calls returned valid MCP results for metrics, logs, trace, lag and checkout analysis. JSON expansion, copy, clear and disconnect worked. |
| 14–15 | PASS | Initial, manual and five-minute timed health checks each made exactly five requests. The timestamp advanced. Each service's preview and raw OpenAPI document loaded. |
| 16–20 | PASS | Seeded five units, observed five and then four through automatic catalog refresh, confirmed checkout, and replayed with the same order ID and idempotency key while stock stayed at four. |
| 21–23 | PASS | Oversized reservation returned HTTP 409 with cleared current checkout controls and separate order history. The remaining four units sold, the catalog showed zero and Sold out, and another request returned HTTP 409. |
| 24–25 | PASS | Both pages fit 320, 375, 768, 1024, 1366 and 1920px in both themes, plus a 1100px simulation of a right-docked DevTools viewport. The mobile menu worked. No unexpected console errors, JavaScript/CSS request failures or broken checked navigation. |

The health clock runs in a separate browser context so its five-minute advance does not send future timestamps to the live MCP tools. Nginx validation, JavaScript syntax checks and the Git whitespace check passed. The backend suite was outside this frontend-only change.

### Screenshots

- [Main page · light](ui-screenshots/desktop-catalog.png)
- [Main page · dark](ui-screenshots/desktop-dark.png)
- [AI Ops · light](ui-screenshots/ops-light.png)
- [AI Ops · dark](ui-screenshots/ops-dark.png)
- [AI Ops · authenticated results](ui-screenshots/ops-console.png)
- [Expanded API reference](ui-screenshots/api-reference.png)
- [Mobile dashboard](ui-screenshots/mobile-catalog.png)
- [Mobile AI Ops](ui-screenshots/mobile-ops.png)
- [Insufficient stock](ui-screenshots/desktop-rejected.png)
- [Confirmed checkout](ui-screenshots/desktop-confirmed.png)

### Contract boundaries

The catalog shows the last quantity returned by the projection. Retries are bounded, and older reads are cancelled. The reservation endpoint supplies no expiry timestamp. The browser refreshes projected stock during the hold window and reports an unusable hold if checkout returns HTTP 409. The AI Ops trace shows correlated logs. Scrape-based rates and counts are estimates, and absent samples remain unavailable.

## Deploy after approval

After approval, publish the reviewed branch from the development checkout.

```sh
git push -u origin feature/ui-enhancement
```

Use the existing VM checkout, Compose project and private environment for [the verified deployment](https://blinkut-flash-sale.duckdns.org). These steps assume the VM already runs the base release for this branch, with Caddy forwarding to the gateway on loopback. Use the same user and Compose flags that launched the existing stack. Include its existing project name or env-file flag if it uses one.

Record the current commit outside the checkout for rollback. Fetch the approved feature branch and verify the change scope before switching the checkout.

```sh
cd /path/to/existing/blinkut-flash-sale
git status --short
previous=$(git rev-parse HEAD)
printf '%s\n' "$previous"
git fetch origin feature/ui-enhancement
release=$(git rev-parse FETCH_HEAD)
git log -1 --oneline "$release"
git diff --stat "$previous" "$release"
```

Proceed from a clean checkout after confirming the fetched SHA is the reviewed release and the file list contains only the frontend, gateway static routes, documentation and browser test. Recreate the gateway to pick up the bind-mounted frontend and Nginx configuration.

```sh
git switch --detach "$release"
sudo docker compose -f compose.yaml -f compose.prod.yaml config --quiet
sudo docker compose -f compose.yaml -f compose.prod.yaml run --rm --no-deps gateway nginx -t
sudo docker compose -f compose.yaml -f compose.prod.yaml up -d --no-deps --no-build --pull never --force-recreate --wait --wait-timeout 60 gateway

base=https://blinkut-flash-sale.duckdns.org
for path in / /ai-ops /ai-ops/ /demo.css /demo.js /theme.js /ops.js /reference.js /vendor/bootstrap-5.3.9.min.css /vendor/bootstrap-5.3.9.min.js; do
  curl -fsS "$base$path" -o /dev/null || exit 1
done
for service in catalog inventory checkout payment notification; do
  curl -fsS "$base/health/$service" || exit 1
  printf '\n'
done
for service in catalog inventory checkout; do
  curl -fsS "$base/docs/$service" -o /dev/null || exit 1
done
```

Open the public URL to check the storefront and links. Run a purchase smoke test only against a dedicated evaluator fixture when setup is already enabled.

To roll back, switch to the previously recorded commit and recreate the gateway in the same Compose project.

```sh
git switch --detach "$previous"
sudo docker compose -f compose.yaml -f compose.prod.yaml up -d --no-deps --no-build --pull never --force-recreate --wait --wait-timeout 60 gateway
curl -fsS https://blinkut-flash-sale.duckdns.org/ -o /dev/null
```
