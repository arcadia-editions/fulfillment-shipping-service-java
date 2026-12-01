# Fulfillment Shipping Service (Java): ZenWave SDD overlay

What every zenwave-sdd skill and agent needs to know about this project: where the models are, its shape, its
commands, and where its test data is. `AGENTS.md` points here.

The placeholders marked `<after generation: ...>` and `<after test data: ...>` are filled in by the skill that
produces the fact (`zenwave-test-data` / `zenwave-test-scenarios` the test data row; `zenwave-gate-check` suggests the
full-suite duration).

## Where things are

Paths are relative to this repository's root. The models live in sibling repositories that must be cloned next to
this one: `../arcadia-editions-architecture` (flows) and `../fulfillment-shipping-api` (this context's ZDL and contracts).
The flow also references the other contexts' ZDLs: `../orders-checkout-api`, `../catalog-inventory-api`,
`../payments-processing-api`, `../notifications-consumer-api`.

| What | Path |
|---|---|
| Business flows (ZFL) | `../arcadia-editions-architecture/business-flows/*.zfl` (today: `place-order-flow.zfl`) |
| Domain models (ZDL), one per bounded context | `../fulfillment-shipping-api/domain-model.zdl` (this service); other contexts: `../<context>-api/domain-model.zdl` |
| API contracts | `../fulfillment-shipping-api/openapi.yml`, `../fulfillment-shipping-api/asyncapi.yml` (published events), `../fulfillment-shipping-api/asyncapi-client.yml` (consumed events), Avro schemas in `../fulfillment-shipping-api/avro/` |
| Glossary and ADRs | `GLOSSARY.md`, `docs/adr/` |
| Domain summary | `docs/domain.md` |
| Board of the flow in progress | `docs/tasks.md` (archived boards in `docs/tasks/`) |
| Model gap proposals | `docs/proposals/` |
| Test data and scenario matrix | `src/test/resources/data.sql` (header: scenario and coverage matrices, chains `C-01`..`C-23` (not contiguous: only those with a Fulfillment case), assumptions A-01..A-09, the fixed test "now" `2026-10-14T10:00:00Z` read by tests through a fixed `Clock`, not yet in the code) and `src/test/resources/data/jpa/Fulfillment/<n>.json` |
| Generation script | `zenwave-scripts.zw` |

**`zenwave-scripts.zw` and `pom.xml` read the models from released packages** (`@import(...)` and `classpath:`):

- artifacts and versions: `com.arcadiaeditions.fulfillment.shipping.fulfillment-shipping:service-all:0.2.0` (the
  `@import` of `zenwave-scripts.zw` and `pom.xml` `fulfillment-shipping-api.version` must match) and, for the consumed
  Avro types (`OrderConfirmedItem`, `OrderConfirmedShippingAddress`),
  `com.arcadiaeditions.orders.checkout.orders-checkout:service-all:0.2.0` (`orders-checkout-api.version`).
  Repository: `https://maven.pkg.github.com/arcadia-editions/arcadia-editions-architecture` (server id `github` in
  `~/.m2/settings.xml`). Folder inside the jar: `com/arcadiaeditions/fulfillment/shipping/fulfillment-shipping/`.
- regenerate: `ZW_FILE=zenwave-scripts.zw node ../api-product-workflows/scripts/zenwave/generate-from-zdl.mjs . .`
  (`jbang zw` does not read `.zw` files; the script turns the `@import` into `-d`). Never `--force`.
- extract the models when their repository is not cloned:

  ```bash
  P=com/arcadiaeditions/fulfillment/shipping/fulfillment-shipping; V=$(grep -o 'service-all:[^")]*' zenwave-scripts.zw | head -1 | cut -d: -f2)
  JAR=~/.m2/repository/com/arcadiaeditions/fulfillment/shipping/fulfillment-shipping/service-all/$V/service-all-$V.jar
  mkdir -p target/models && unzip -o -q -j "$JAR" "$P/*.zdl" "$P/*.yml" -d target/models
  ```

- staleness check (prints nothing when the packaged copy matches the working copy):
  `for f in domain-model.zdl openapi.yml asyncapi.yml asyncapi-client.yml; do diff -q --strip-trailing-cr "../fulfillment-shipping-api/$f" "target/models/$f"; done`
- release a model change: in `fulfillment-shipping-api`, run `artifact-release.yml` (workflow_dispatch) for each changed
  artifact (`domain-model`, `openapi`, `asyncapi-all`; it stamps the file versions and updates the architecture
  manifest), then `service-all`; bump `fulfillment-shipping-api.version` and the `@import`; regenerate. A change to the
  consumed orders Avro types: release `orders-checkout-api` and bump `orders-checkout-api.version`.
- residual coupling to `main` (not pinned by the package): the generated `asyncapi-client.yml` `$ref`s the producers'
  `asyncapi.yml` on `main` (`orders-checkout-api`: `order-confirmed-event-v1`, `order-cancelled-event-v1`;
  `payments-processing-api`: `payment-captured-event-v1`) and `api-contract-commons` traits and error topics on
  `refs/heads/main`; `domain-model.zdl` `apis { asyncapi client OrdersCheckoutApi / PaymentsProcessingApi }` points at
  `main` of those repositories.

**The ZFL's `@zdl(...)` paths** (`../../<context>-api/domain-model.zdl`, relative to `business-flows/`) resolve to
the sibling clones above; no mapping needed. This service owns `fulfillment-shipping-api/domain-model.zdl` only.

## Shape

- Deployment: **microservices** (one bounded context per repository; Kafka and AsyncAPI with Avro payloads, Schema
  Registry; ZDL consumers use `@asyncapi`).
- Code already in place: yes (`zenwave-tasks-from-code-and-models`). Generated with ZenWave SDK: yes (commit `83d78b3`; regenerated from service-all 0.2.0 with no code change);
  service methods and event listeners are still the generated `TODO`s.
- Stack: Java 25, Spring Boot 4.1.2, Spring Cloud Stream (Kafka), MapStruct, ArchUnit, Maven (no wrapper: `mvn`).
- Persistence: `jpa` (PostgreSQL; Testcontainers via docker-compose in tests). Events: transactional outbox
  (ADR 0003): the generated producers publish to Spring Modulith's JDBC event publication registry, externalized
  through Spring Cloud Stream after commit (`EventExternalizationConfiguration`).
- Organization prefix and packages: `com.arcadiaeditions` (base package `com.arcadiaeditions.fulfillment.shipping`),
  `CleanHexagonalProjectLayout`: `core.domain`, `core.application`, `core.inbound`, `core.outbound`,
  `adapters.web`, `infrastructure` (JPA), `config`; generated AsyncAPI SDK outside the hexagon in
  `asyncapi.provider` (`asyncapi.yml`) and `asyncapi.client` (`asyncapi-client.yml`), Avro models in `events.avro`.

## Commands

```bash
# JDK and tools: Java 25 and Maven on PATH (SDKMAN), JBang with the `zw` alias, Docker
export JAVA_HOME=~/.sdkman/candidates/java/current
# regenerate after a model change (the person runs it; never the orchestrator or its workers):
# the 3 plugin blocks of zenwave-scripts.zw, in order (BackendApplicationDefaultPlugin, OpenAPIControllersPlugin,
# SpringWebTestClientPlugin), with the @import as -d. Never --force:
ZW_FILE=zenwave-scripts.zw node ../api-product-workflows/scripts/zenwave/generate-from-zdl.mjs . .
# Then: mvn -DskipTests clean test-compile (runs the OpenAPI / AsyncAPI Maven generators) and review git diff.
# compile, and collect MapStruct warnings
mkdir -p target && mvn -q -DskipTests clean compile 2>&1 | tee target/compile.log
# focused tests of a task (the implementer runs only these)
mvn -q test -Dtest='<TestClass>'
# full suite with integration tests and containers (once per slice review)
# about 5 minutes (282 s, 2026-11-26, with the outbox; mvn -q verify -Dmaven.test.failure.ignore=true); needs Docker (Testcontainers starts the
# docker-compose PostgreSQL / Kafka / Schema Registry: test stack on 5832/9492/8481/2581 per ADR 0004; local dev on the defaults 5432/9092/8081/2181).
# Surefire failures stop the build before the integration tests: add -Dmaven.test.failure.ignore=true to see both.
# known failing at the baseline (2026-11-26, unchanged by the outbox), each fixed by a board task (docs/tasks.md tests:):
#   FulfillmentRepositoryIntegrationTest.updateTest: generated test asserts Instant.now() and embedded objects without equals -> T-01
mvn -q verify
# lint the models
bash .zenwave/bin/lint-zdl.sh --strict ../fulfillment-shipping-api/domain-model.zdl
# export the Hibernate DDL (JPA)
bash .claude/skills/zenwave-test-data/scripts/export-ddl.sh
```

The orchestrator gives the workers the focused command (with the task's `tests:`) and the reviewer the full one.

## Project rules

- Naming conventions (ids, channels, topics): `.claude/skills/zenwave-grill-models/references/zenwave-languages/asyncapi-naming-conventions.md`;
  shared AsyncAPI traits, bindings and error topics in `../api-contract-commons/`.
- Tests: `*Test` run with Surefire (`mvn test`), `*IT` / `*IntegrationTest` with Failsafe (`mvn verify`). Prefer
  in-memory repositories and vertical tests over Mockito; adapters to external resources are tested with
  Testcontainers.
- Generated at build time into `target/` (never edit): OpenAPI interfaces and `*DTO`s, the AsyncAPI SDK.
- Format with `mvn spotless:apply`.
- Decisions already taken that the models don't show (`docs/adr/`): 0001 core.application uses the generated event
  producers; 0002 stand-in fulfillment decision (postalCode `00000` fails `CARRIER_UNAVAILABLE`; stand-in carrier
  values on markReadyToShip); 0003 transactional outbox with Spring Modulith (events leave after commit; table
  `event_publication`). Gate review of place-order-flow: `docs/gate/`. For a reference
  implementation of the same flow, see `../arcadia-editions-modulith-service-java/docs/zenwave-sdd-overlay.md`
  (Project rules) and its ADRs.
