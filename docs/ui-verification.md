# Frontend verification and rollout

The flash sale page is served from the gateway's existing read-only bind mount. The UI uses Bootstrap 5.3.9 from the repository, with the upstream MIT license and SHA-384 integrity hashes. [Bootstrap asset reference](https://getbootstrap.com/docs/5.3/getting-started/introduction/).

The UI reads catalog quantities, order statuses and service health from the existing gateway endpoints. Catalog availability is a snapshot. The inventory service makes the reservation decision.

## Local verification

Browser checks used Chrome 159 against the local Nginx gateway and Compose services, with isolated test data and generated local secrets. The local mock payment delay was six seconds to make intermediate states visible.

| Check | Observed result |
| --- | --- |
| Evaluator setup | Seeded an isolated store and issued a buyer token. An existing buyer token also worked when pasted on mobile. With setup disabled, a real HTTP 404 displayed an explanation inside the modal. |
| Catalog | Catalog returned real projected quantities. Selecting a card populated the reservation product field. |
| Reservation and checkout | Reservation and checkout passed their existing payload and header checks. Checkout showed payment pending and advanced to confirmed. A checkout replay reused the idempotency key and returned the same order ID. |
| Order polling | Both automatic polling and **Check order** returned the order status. |
| Sold out | After the last unit sold, the catalog showed zero available and **Sold out**. A further reservation returned HTTP 409 and displayed an explanation. |
| Payment failure | The local mock payment declined the order with `FAILURE_PERCENT=100`. The order reached `FAILED` and the catalog projected the released stock. |
| Service health | The UI rendered the five statuses returned by the health endpoints. All five reported UP during the passing walkthrough. |
| OpenAPI and AI Ops | All three OpenAPI links opened existing specifications. The UI linked to the AI Ops guide. Gateway requests without credentials received 401 for MCP and the monitoring summary, and the Grafana path returned 404. |
| Responsive layout | Checked 1440px desktop and 390px mobile. On mobile the catalog and checkout stacked without horizontal overflow. |
| Backend regression | `mvn -B test` passed 25 tests with zero failures, errors or skips. Docker-backed PostgreSQL contention coverage made 100 concurrent requests for 17 units and verified 17 reservations and 83 sold-out responses. |
| Gateway and assets | `nginx -t` and `node --check infra/demo/demo.js` passed. Local Bootstrap files matched the published SHA-384 hashes. |

### Reproduce locally

1. Follow the [local setup instructions](../README.md#local-development) with a dedicated test environment. Set `EVAL_ENABLED=true` only for this test, and optionally set `PAYMENT_DELAY_MS=6000` to observe the pending state.
2. Open `http://127.0.0.1:8080/` and select **Evaluator setup**. Seed a fresh store and product with one unit, then select **Read catalog**. If the projection is still catching up, read again.
3. Select the product, reserve one unit, and select **Checkout**. Watch payment pending transition to confirmation. Use **Check order** to manually refresh or **Replay checkout** to submit the same checkout with its existing idempotency key. Read the catalog again after projection catches up, then try another reservation to see the HTTP 409 message.
4. On the same isolated stack, set `FAILURE_PERCENT=100` and run `docker compose up -d --no-deps --force-recreate payment`. Seed a different store, reserve, and check out. Observe order failure and refresh the catalog to see the released stock. Restore the local failure flag after this check.
5. Use a narrow viewport for the mobile layout. Under **Developer resources**, open each of the OpenAPI links and the AI Ops guide.

### Screenshots

- [Desktop catalog](ui-screenshots/desktop-catalog.png)
- [Evaluator setup](ui-screenshots/evaluator-setup.png)
- [Pending payment](ui-screenshots/desktop-pending.png)
- [Confirmed order](ui-screenshots/desktop-confirmed.png)
- [Sold-out catalog and reservation response](ui-screenshots/desktop-sold-out.png)
- [Failed payment](ui-screenshots/desktop-failed.png)
- [Mobile catalog](ui-screenshots/mobile-catalog.png)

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
for path in / /demo.css /demo.js /vendor/bootstrap-5.3.9.min.css /vendor/bootstrap-5.3.9.min.js; do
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
