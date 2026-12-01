VERDICT S3: FIX     (T-16 PASS on both axes; T-17 has one FIX FIRST: an assertion that proves nothing)
VERDICT S4: PASS    (T-18)
VERDICT T-21: PASS
SLICE: S3 + S4 + T-21   RANGE: ae0d07c..63a4238   REVIEWER: claude-opus (implementers: claude-sonnet, grok-4.7)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S3S4, 23:40-23:47, 7 min, EXIT 0)
  → 37/39 in the first run; flaky container start, green after one focused rerun.
  Surefire 26/26: ArchitectureTest 2, ClockConfigurationTest 1, FulfillmentShippingServiceTest 14,
  OrderCancelledConsumerServiceTest 2, OrderConfirmedConsumerServiceTest 2, PaymentCapturedConsumerServiceTest 2,
  StandInFulfillmentDecisionTest 2, FulfillmentRepositoryInMemoryTest 1.
  Failsafe 13/13 green, 2 errored once: PlaceOrderFlowCompletedIntegrationTest 2, TransactionalOutboxIntegrationTest 2,
  StreamBindingsIntegrationTest 3, FulfillmentRepositoryIntegrationTest 6 (updateTest included).
  - FLAKY  PlaceOrderFlowCancelledIntegrationTest (captureFailed, fulfillmentFailed): the ApplicationContext did not load.
    `ContainerLaunchException: Timed out waiting for URL to be accessible (http://localhost:8481/subjects should return
    HTTP [200])`, caused by `SocketException: Unexpected end of file from server`. Schema Registry was slow on a cold
    start while another project's stack (5632/9292/8281/2381) was starting next to it.
  - The focused rerun passed 2/2 (238 s, 5 min wall, its own compose start on 5832/9492/8481/2581):
    `mvn -q verify -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false
    -Dit.test=PlaceOrderFlowCancelledIntegrationTest -Dmaven.test.failure.ignore=true`.
  - I stopped no containers. The other project's stack ran alongside ours on its own ports, with no collision.
BASELINE: untouched. git diff --stat ae0d07c..63a4238 over *.zfl, *.zdl, *openapi*.yml, *asyncapi*.yml and
  src/test/resources/data* returns nothing. The models match their tags: the ZFL has no diff against
  baseline/place-order-flow-5, and domain-model.zdl has no diff against release/service-all/v0.2.0.

S2 FOLLOW-UP (review-S2.md, javadoc reason for fresh orderIds)
- resolved in content. PlaceOrderFlowCancelledIntegrationTest.java:87-91 and PlaceOrderFlowCompletedIntegrationTest.java:73
  now say the Kafka topic outlives runs and a fresh consumer group reads it from earliest. The database is no longer
  blamed.
- partial in form. The Completed IT line 73 is now one javadoc line of 223 columns (see STANDARDS). S2 had confirmed that
  no line in the range went over 120.

MODEL AXIS

S3 (path: OrderConfirmed > scheduleFulfillment[FulfillmentFailed] > ... > OrderCancelled > cancelFulfillment (no-op))
- FIX FIRST  T-17 PlaceOrderFlowCancelledIntegrationTest.java:176-194  "no FulfillmentScheduled for a failed
  fulfillment" is asserted on a consumer that has read nothing. The board (T-17) and zfl:184-188 require "publishes
  FulfillmentFailed ... and no FulfillmentScheduled".
  - scheduledKafka is created in @BeforeEach and polled only once, at line 178: a single 500 ms poll
    (KafkaTestSupport.java:65-67). A fresh group cannot discover its coordinator, join, get an assignment and fetch
    within that one poll.
  - Confirmed in the rerun log. Consumer `place-order-flow-failed-sched-it-9ab75c32...` only reached "Discovered group
    coordinator", "(Re-)joining group" and then "sending LeaveGroup ... consumer is being closed". It never logged
    "Adding newly assigned partitions" and never fetched, so `byOrderId(...).isEmpty()` passed on an empty list.
  - The code is right: the unit test FulfillmentShippingServiceTest#scheduleFulfillmentFailedTest proves no Scheduled
    in memory. The flow test proves nothing on Kafka for this clause.
  - Fix: the marker order publishes a FulfillmentScheduled on that same topic (line 170). Call
    `scheduledKafka.awaitByOrderId(markerOrderId, FulfillmentScheduled::getOrderId)` before the assertion, so the
    consumer has caught up past the failed order's commit before "isEmpty" is checked.
- NOTE  T-16 FulfillmentShippingServiceImpl.java:57-91 matches zdl:130-133, zdl:160-167, zfl:184-188 and ADR 0002.
  - Redelivery is checked first (findByOrderId; no change, no event). The decision is taken only for a new order.
  - FAILED path: fulfillmentId is a UUIDv7 from the Clock, status FAILED, failedAt from the Clock, failureReason from
    the port. It saves, then emits exactly one FulfillmentFailed and returns; there is no FulfillmentScheduled.
  - EventsMapper.java:17 maps reason from failureReason, and customerId maps implicitly. The unit test checks the
    payload, the UUID version and timestamp, the stored row and redelivery of the failed order.
  - StandInFulfillmentDecision answers 00000 → CARRIER_UNAVAILABLE and anything else → scheduled, as ADR 0002 and
    data.sql A-02 say.
- NOTE  T-17 apart from the finding above, the flow test proves the slice's fulfillment-side end.
  - An OrderConfirmed of C-23 shape with a fresh orderId becomes FAILED CARRIER_UNAVAILABLE at TestClock.NOW.
  - Exactly one FulfillmentFailed reaches fulfillment-shipping.fulfillment-failed.event.avro.v1 with the right fields.
    It is awaited, then polled for 1 s more.
  - The following OrderCancelled leaves the row FAILED, with cancelledAt null, and publishes no FulfillmentCancelled.
    The marker order's FulfillmentCancelled shows the earlier message was consumed (zfl:311-320).
  - The voidPayment, releaseStock and cancelOrder steps belong to other repositories (board scope).
- NOTE  T-16 FulfillmentDecision.java:8 takes only the postalCode. The reference modulith passes a DecisionRequest
  (orderId, postalCode, country, items). ADR 0002 decides on the postal code only, so the narrower port is enough
  today. A real warehouse adapter would widen the port, which is a core change and not only a new adapter, as ADR
  0002's Consequences assume.
- NOTE  nothing out of scope: no new field, endpoint, event or channel.

S4 (markReadyToShip, outside the flow's command list: zfl:30, zfl:54-56, zfl:215-217)
- NOTE  T-18 FulfillmentShippingServiceImpl.java:108-135 matches zdl:142-144, zdl:169-177, zfl:215-217 and
  ADR 0002 "Ready to ship".
  - The state guard comes first: C-22, READY_TO_SHIP, gets InvalidStateTransitionException. The capture guard comes
    next: C-20 gets PaymentNotCapturedException naming FUL-020 and "payment not captured". Both throw before any
    mutation; the tests check that the stored row is unchanged and that no event was sent.
  - Allowed (C-01): READY_TO_SHIP, readyAt from the Clock, carrierCode STAND-IN, trackingNumber TRK-FUL-001, saved,
    and one FulfillmentReadyToShip with every field checked.
  - No inbound adapter was added: no change under adapters/, and the ZDL method has no HTTP verb. The structure is the
    same as the reference modulith FulfillmentShippingServiceImpl.java:94-115, plus the stand-in carrier values the
    modulith does not set.
- NOTE  T-18 FulfillmentShippingServiceTest.java (markReadyToShipWithoutCaptureIsRefusedTest) asserts
  `RuntimeException` and the message text, not `PaymentNotCapturedException`. It would still pass if another
  RuntimeException carried the same words. Asserting the type would make the test say what it means.

T-21 (ADR 0004)
- NOTE  T-21 meets every point of the ADR's Decision.
  - docker-compose.yml:16,25,30-31,38,47 publish `${VAR:-default}`, and the Kafka advertised external listener uses
    `${KAFKA_PORT:-9092}`. The ports inside the compose network (kafka:19093, zookeeper:2181, schema-registry:8081)
    are unchanged.
  - DockerComposeInitializer.java:38-60 sets 5832/9492/19492/8481/2581 with withEnv. Lines 81 and 103-105 probe only
    the test ports. Lines 95-99 export DATASOURCE_URL, KAFKA_BOOTSTRAP_SERVERS and SCHEMA_REGISTRY_URL, and line 68
    waits for Schema Registry with Wait.forHttp("/subjects").
  - application-test.yml:8-12 uses the test ports; application-default.yml:6-10 keeps the defaults. The overlay
    Commands section is updated.
  - "Check after the change" grep (without target/, .zenwave/, .git, .claude) for 5832/9492/8481/2581/19492 and the
    defaults:
    - test ports appear only in test config, the initializer, the overlay and the board;
    - defaults appear only in the compose `:-` fallbacks, container-internal addresses, application-default.yml and
      docs.
  - The ADR's "SCHEMA_REGISTRY_URL fallback in application.yml" and "test fallbacks" do not exist in this repository:
    application.yml:46 and the ITs' @Value("${SCHEMA_REGISTRY_URL}") have no default. Nothing to change.
  - Proven in this run: our stack came up on 5832/9492/8481/2581 while another service's +200 stack was up, with no
    bind error and no reuse of the foreign stack.
- NOTE  T-21 DockerComposeInitializer.java:65-68 leaves the Schema Registry wait at the Testcontainers default
  (60 s). That was the flaky start of this run, on a cold start next to another stack.
  - A `.withStartupTimeout(Duration.ofMinutes(3))` on that wait strategy would absorb it.
  - The ADR does not ask for it, so this is not a defect of T-21.
- NOTE  T-21 DockerComposeInitializer.java:81 behaved well after the failed start.
  - The compose stack stayed up, and the next context took the "Test Docker stack already listening" branch (suite log
    23:45:56). That is why PlaceOrderFlowCompletedIntegrationTest and the later ITs ran green in the same JVM.
  - This was fine here. A half-started stack would be reused the same way.

Range-level: zenwave 2.10.0-SNAPSHOT (2bc4fbf)
- NOTE  The generated outbox producer is null-safe, so the explicit producer headers are no longer needed. In
  target/generated-sources/.../DefaultFulfillmentShippingEventsProducer.java:64-75 and :80-91, a null `headers`
  becomes `new ...Headers()` before the binding is put. Recommendation in STANDARDS.
- NOTE  pom.xml:46 pins a SNAPSHOT. The build now depends on a locally installed zenwave-sdk 50fe7434 build; another
  machine or CI resolves whatever 2.10.0-SNAPSHOT the repository holds. This was the person's decision; pin the
  release once 2.10.0 ships.

STANDARDS AXIS
- SHOULD FIX  FulfillmentShippingServiceImpl.java:77-79, 87-89, 131-133, 156-158  These comments now state a constraint
  that is false: "the generated default producer ... puts the binding into the headers: not null" / "they must not be
  null". Since 2.10.0-SNAPSHOT a null is safe (see the range-level NOTE).
  - The headers themselves are harmless (an empty map). My judgment: they should go. Return to the generated one-arg
    overloads (`eventsProducer.onFulfillmentFailed(fulfillmentFailed)`), as the sibling orders-checkout does
    (OrdersCheckoutServiceImpl.java:88,114,121,141) and as the reference modulith does (FulfillmentShippingServiceImpl.java:83,90,113).
    This removes a workaround whose reason is gone.
  - If they stay, at least the four comments must go, because they mislead the next reader.
- SHOULD FIX  PlaceOrderFlowCompletedIntegrationTest.java:73  One-line javadoc of 223 columns, written by T-17
  (63f5c65).
  - Every other line the range touches is within 120 columns. S1 flagged long javadoc lines, and S2 confirmed them
    fixed.
  - Spotless will not catch it: pom.xml:288 has formatJavadoc false. Wrap it as the Cancelled IT javadoc at 87-91 is
    wrapped.
- NOTE  PaymentNotCapturedException.java:1 is in core.application.
  - The sibling orders-checkout puts its business-refusal exception, StockUnavailableException, in core.inbound, the
    service contract. The ArchitectureTest only lets Adapters see CoreInbound and Domain.
  - No adapter calls markReadyToShip today (ADR 0002), so nothing breaks. A future warehouse adapter could not catch
    this type without moving it to core.inbound. Its text matches the reference modulith word for word.
- NOTE  ServicesInMemoryConfig.java:25 writes the fully qualified
  `new com.arcadiaeditions...infrastructure.decision.StandInFulfillmentDecision()` inline, where the rest of the file
  uses imports. This is minor.
- NOTE  The new code follows the conventions next to it:
  - FulfillmentDecision is an outbound port in core.outbound, and its adapter is in infrastructure.decision, as the
    infrastructure/package-info.java says and the ArchitectureTest allows (green).
  - clock.instant() and UuidV7 are used as in the S1 code;
  - the in-memory vertical tests do not use Mockito;
  - the IT is named *IntegrationTest and runs under Failsafe;
  - the record factory names (scheduledResult / failed) follow the modulith.
- NOTE  T-21 DockerComposeInitializer.java:90-92 still logs `container.getServicePort(...)`, which is the Testcontainers
  socat ambassador port (for example 33210), under "DockerCompose exposed port". The exported value is the fixed host
  port. The log line misleads anyone debugging ports; log `service.hostPort` instead, or drop the line.
- NOTE  Commits: every non-merge commit in the range has the AI-Agent, AI-Model and AI-Orchestrator trailers, and all
  are unsigned (git %G? N), as AGENTS.md requires.
  - The board at 63a4238 still shows T-17 [/] and the S3/S4 reviews [ ]. These updates belong to the orchestrator.
- NOTE  Environment: the full suite took 7 min, with a cold compose start next to another stack. The focused rerun of
  one IT class took 5 min. The overlay says "about 5 minutes".

PROPOSALS: none
NOT CHECKED:
  - GLOSSARY.md: it is in neither this repository nor any sibling (as in S2), so the terms were checked against the
    ZDL and ZFL only. The ZFL/ZDL terms are used: FulfillmentFailed, failureReason, CARRIER_UNAVAILABLE,
    markReadyToShip, paymentCapturedAt.
  - markReadyToShip against JPA and the outbox: it has no IT. The refusal relies on @Transactional rollback, and the
    event leaves after commit; only the in-memory test covers it.
  - The Kafka path of an OrderConfirmed redelivered for a FAILED fulfillment: the unit test covers it; the flow test
    does not (T-17 does not require it).
  - group.initial.rebalance.delay.ms of the cp-kafka image: not read. The rerun log alone confirms the vacuous poll.
