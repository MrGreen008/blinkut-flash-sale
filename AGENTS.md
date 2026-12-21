# Working agreements

- Read [the brief](docs/requirements.md) first. Preserve its evaluator paths, wire names, statuses and raw signature bytes. Keep assumptions in README.
- Java 17, Spring Boot 3, Maven. Keep domain state and Flyway changes in the owning service. Use HTTP between owners and write the outbox inside each state transaction.
- Run `mvn test` with Docker available. Exercise concurrency on real PostgreSQL. Record actual outcomes and unresolved issues in docs.
- Use environment secrets and generated test keys. Keep setup off by default. Never publish, deploy or incur charges without approval.
- Stop at the requested slot. Keep changes explainable in a solo walkthrough.
