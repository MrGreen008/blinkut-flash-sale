# Frontend verification and rollout

The gateway serves the dashboard, the AI Ops console, and pinned Bootstrap 5.3.9 from the repository. Both pages use a pre-render theme preference and share the same styling. The browser console follows the initialization and JSON response flow in the existing MCP client. Its calls go to the existing authenticated `/mcp` endpoint. [Bootstrap asset reference](https://getbootstrap.com/docs/5.3/getting-started/introduction/).

## Local verification

The focused Chrome walkthrough uses isolated test stores, the existing Compose services, and the local mock payment provider. The local gateway is at `http://127.0.0.1:18080/`. Use the existing private evaluator environment for this workstation. Its files are ignored by Git.

```powershell
docker compose -p blinkut-ui-local --env-file .env.ui-local -f compose.yaml -f compose.prod.yaml -f .env.ui-compose.yaml -f .env.ui-ports.yaml up -d --no-build gateway redis payment notification mcp alloy
```

### Observed results

| Check | Local result |
| --- | --- |
| Evaluator and buyer | Seeded five units and selected the product automatically. The catalog displayed five actual units. Buyer ID, expiry, explicit clipboard copy, and existing-token verification worked. Invalid input, an invalid buyer token, a real seed conflict with an outstanding hold, and HTTP 404 with the local evaluator disabled showed the appropriate errors. |
| Reservation and checkout | Reserving one unit updated the catalog to four. Checkout confirmed, manual polling worked, and replay used the same idempotency key and returned the same order ID. A five-unit request returned 409 and cleared the current order controls and old IDs. Buying the remaining four displayed Sold out, and another request returned a clean rejection. |
| Retry and expiry | After a server-accepted reservation response was dropped in the browser test, retry reused the same key and created only one hold. A simulated HTTP 429 honored a two-second Retry-After and reused its key. With a local 24-second hold, stock recovered in the catalog before a late checkout returned 409. |
| Payment failure | At local `FAILURE_PERCENT=100` the order reached `FAILED`. Catalog stock returned from four to five. The failure flag and reservation TTL were restored after testing. |
| Health | The browser clock advanced five minutes to exercise automatic refresh. Manual refresh, an injected gateway 502 with stale prior UP, and an injected 503/DOWN response were verified. Stopping the actual local Inventory container showed Unreachable; restarting it returned UP. |
| Responsive and accessibility | Chrome 159 checks at 1920, 1440, 1280, 1024, 768, 390 and 320px in both themes on both pages. No horizontal page overflow. System dark preference, persistence between pages, small modal bounds, and keyboard operation of a section toggle were verified. |
| AI Ops | Real authenticated MCP calls returned service metrics, 50 sanitized logs, 16 correlated records across services, two lag series, and comparative checkout incident evidence. Missing baseline data was shown as No data. Token-free and incorrect-token calls returned 401. Copy and disconnect worked. No credentials appeared in the screenshots, page text, browser storage or URLs. |
| Developer resources | All three OpenAPI specs opened in the browser. The external GitHub AI Ops guide returned HTTP 200. |
| Regression | `mvn -B test` passed all 25 tests, with zero failures, errors or skips. The real PostgreSQL contention test verified 17 reservations and 83 sold-out responses for 100 concurrent requests against 17 units. |
| Database conservation | The existing `load/audit.sql` returned zero difference and zero oversold units for the success, expiry, retry and payment-failure stores. The success store finished at 0 available / 5 confirmed, expiry at 3 / 0, retry at 1 / 2, and failure at 5 / 0, with zero active holds across those stores. |
| Static validation | The new scripts passed `node --check` and the local gateway passed `nginx -t`. No uncaught page errors appeared in the passing Chrome checks. |

### Repeat the walkthrough

From a fresh checkout, follow the [local development instructions](../README.md#local-development) and use `http://127.0.0.1:8080/` with the default Compose ports. Enable evaluator setup only in the isolated local environment. For manual verification:

1. Seed five units for a fresh store and product. The modal closes after a confirmed seed; the page shows the buyer ID, expiry, and the seeded product's catalog projection.
2. Reserve one unit and watch availability fall to four. Check out, observe confirmed status, and replay checkout to verify the same order ID. Try to reserve five. The current attempt should show an HTTP 409 rejection and no checkout actions, with the successful order retained in separate history.
3. Purchase the remaining four units, observe the sold-out badge, and attempt one more reservation. Expand or collapse the catalog, inventory and checkout panels without clearing the current transaction.
4. To exercise declined payment on a dedicated local stack, set `FAILURE_PERCENT=100` and recreate only its payment service with `docker compose up -d --no-deps --force-recreate payment`. Seed a fresh store, reserve, check out, and observe released stock after failure. Restore the failure flag and recreate the service again.
5. For expiration, wait past the local reservation TTL without submitting checkout. Stock checks during the hold window read the catalog projection. A later checkout can confirm the hold is no longer usable.
6. Open `/ai-ops`, connect with the private local MCP token, and run the five read-only tools individually. For tracing, copy the correlation ID from a dashboard transaction. Open an OpenAPI spec and the external AI Ops guide under Developer resources.

### Contract boundaries

- The catalog provides projected quantities without a projection version or reservation status. Automatic refresh retries are bounded and display the last actual stock it received. The browser cannot prove when a particular reservation expired from catalog changes. Checkout HTTP 409 indicates an unusable hold, which the UI labels separately from an order's status.
- Buyer and MCP credentials are kept separately in page memory. Only the light/dark preference is stored across reloads. An unresolved order keeps polling with backoff while the dashboard is open and its buyer credential is valid. The public reserve response includes the reservation ID only, so the UI does not present a client-side expiry countdown.
- Health distinguishes a readable service status from a gateway error or timeout. An unreachable service can show its previous result as stale. A transient Inventory outage from the earlier walkthrough has no captured response to attribute; startup timing and connection failures are verified locally with controlled checks.

### Screenshots

- [Desktop light](ui-screenshots/desktop-catalog.png)
- [Desktop dark](ui-screenshots/desktop-dark.png)
- [Mobile](ui-screenshots/mobile-catalog.png)
- [Confirmed checkout](ui-screenshots/desktop-confirmed.png)
- [Rejected reservation](ui-screenshots/desktop-rejected.png)
- [AI Ops console](ui-screenshots/ops-console.png)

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

Proceed from a clean checkout after confirming the fetched SHA is the reviewed release and the file list contains only the frontend, gateway static routes and documentation. Recreate the gateway to pick up the bind-mounted frontend and Nginx configuration.

```sh
git switch --detach "$release"
sudo docker compose -f compose.yaml -f compose.prod.yaml config --quiet
sudo docker compose -f compose.yaml -f compose.prod.yaml run --rm --no-deps gateway nginx -t
sudo docker compose -f compose.yaml -f compose.prod.yaml up -d --no-deps --no-build --pull never --force-recreate --wait --wait-timeout 60 gateway

base=https://blinkut-flash-sale.duckdns.org
for path in / /ai-ops /demo.css /demo.js /theme.js /ops.js /vendor/bootstrap-5.3.9.min.css /vendor/bootstrap-5.3.9.min.js; do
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
