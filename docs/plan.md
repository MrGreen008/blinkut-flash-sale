# Implementation plan

1. **Foundation** — five runnable Boot apps, separate database credentials, Flyway histories, gateway, client and internal authentication. Gate on actual application startup, health, SpringDoc and authentication tests.
2. **Inventory** — evaluator setup, reserve, ownership, expiry and terminal transitions. Gate on HTTP contracts, real PostgreSQL contention, stock conservation and outbox rollback.
3. **Checkout** — persist the intent before contacting payment, recover work from the database, sign and verify exact bytes, close the timeout and expiry races. Gate on unit tests, duplicate requests, crash/retry scenarios and end-to-end HTTP tests.
4. **Handoff** — verify packaging and Compose configuration, update evidence and list remaining gaps. Stop before publishing, consuming, caching, load testing or deployment.
