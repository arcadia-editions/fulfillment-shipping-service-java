# 0004. Test Docker host ports are offset by 100 × the HTTP port's last digit

Status: accepted, 2026-11-30 (decided by the person; same rule as catalog-inventory ADR 0005). Implemented:
T-21 of place-order-flow (2026-11-30), verified by the S3/S4 review against this Decision and its grep check.

## Context

Several Arcadia services run their integration tests on the same machine at once, each starting its docker-compose
stack with Testcontainers. All of them published the default host ports 5432 (PostgreSQL), 9092 (Kafka),
8081 (Schema Registry) and 2181 (ZooKeeper). Two things went wrong:

- Test runs failed with `Bind for 0.0.0.0:5432 failed: port is already allocated` whenever another project's stack
  was up.
- `DockerComposeInitializer` skips Testcontainers when the ports are already open. Tests then ran silently against
  another project's PostgreSQL and Kafka, and could consume its test messages.

We rejected a lock across projects: it serializes every integration run on the machine. A plain `+X` offset puts
Schema Registry on 808X, which other services use as HTTP ports. Local development is not affected: one developer
runs one stack at a time, and other services expect the defaults there.

## Decision

- **Only the test stack moves.** `docker compose up` and the default profile keep 5432 / 9092 / 8081 / 2181.
- X = the last digit of the service's HTTP port (`server.port`). This service is 8104, so X = 4.
- Test host port = default port + 100 × X. Only host-side ports change. Ports inside the compose network
  (`kafka:19093`, `zookeeper:2181`, `schema-registry:8081`) stay as they are.

| service | default (local dev) | tests (X = 4) | compose variable |
|---|---|---|---|
| PostgreSQL | 5432 | 5832 | `POSTGRES_PORT` |
| Kafka, external listener (advertised `${HOST:-localhost}`) | 9092 | 9492 | `KAFKA_PORT` |
| Kafka, second host mapping | 19092 | 19492 | `KAFKA_PORT_2` |
| Schema Registry | 8081 | 8481 | `SCHEMA_REGISTRY_PORT` |
| ZooKeeper | 2181 | 2581 | `ZOOKEEPER_PORT` |

- `docker-compose.yml` publishes each host port as `${VAR:-default}`. Kafka's advertised external listener uses the
  same variable, because clients must be told the host port.
- `DockerComposeInitializer` sets the test values with `withEnv`, probes them in its "already running" check, and
  exports `DATASOURCE_URL`, `KAFKA_BOOTSTRAP_SERVERS` and `SCHEMA_REGISTRY_URL` (schema-registry waited with
  `Wait.forHttp("/subjects")`). `application-test.yml`, test fallbacks such as
  `env.getProperty("SCHEMA_REGISTRY_URL", ...)` and tests asserting the URL use the test ports.
- These stay at the defaults: `application-default.yml`, the `SCHEMA_REGISTRY_URL` fallback in `application.yml`.
- For X = 0 to 9 no test port falls on 808X or 810X. Two services must not share the same X.
- The other services apply the same rule in their own repositories: 8101 → +100, 8102 → +200, 8103 → +300, 8105 → +500.
- ZFL, ZDL, API contracts and approved test data are untouched.

## Consequences

- This service's tests no longer clash with the other services' test stacks, and they no longer reuse a foreign
  stack by accident.
- A local stack on the default ports (`docker compose up`) and a test run can be up at the same time.
- AFK prompts and routing that wait for free ports check the test ports 5832, 9492, 8481 and 2581. Never stop or remove
  containers this service did not start.
- Check after the change: grep the repo (without `target/` and `.zenwave/`) for 5832/9492/8481/2581 and the defaults;
  defaults may remain only in local-dev config and container-internal addresses.
