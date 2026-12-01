VERDICT: PASS
SLICE: S1   RANGE: 094cc60..ecbad31
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S1) → 27 of 29 passed in the full run; the other 2
  never started and passed on a focused rerun. Nothing failed an assertion, nothing is flaky.
  Surefire 16/16: ArchitectureTest 2, ClockConfigurationTest 1, FulfillmentShippingServiceTest 8,
  OrderConfirmedConsumerServiceTest 2, PaymentCapturedConsumerServiceTest 2, FulfillmentRepositoryInMemoryTest 1.
  Failsafe, full run 3 (20:13-20:21): TransactionalOutboxIntegrationTest 2, StreamBindingsIntegrationTest 3 and
  FulfillmentRepositoryIntegrationTest 6 passed (updateTest included). PlaceOrderFlowCompletedIntegrationTest 2 errored
  at context load: "ContainerLaunchException: Timed out waiting for container port to open (localhost ports: [33075,
  9092, 19092])". This was the first compose start of the JVM and Kafka did not open its port within the 60 s wait. The
  next context in the same run started the stack and passed.
  Focused rerun (mvn -q verify -Dit.test=PlaceOrderFlowCompletedIntegrationTest -Dtest=NoSuchTest
  -Dsurefire.failIfNoSpecifiedTests=false, 20:22-20:30) → 2/2 passed. These errors came from the environment, not the
  code: the test never ran, so it is not flaky.
  Runs 1 and 2 are not valid (the port race): "Bind for 0.0.0.0:2181 / 0.0.0.0:9092 failed: port is already allocated".
  Stacks from catalog-inventory-service-java (.zenwave/work/T-34 and others) started after the 3 clear polls, while
  Surefire was running (Failsafe starts about 9 min after mvn starts).
BASELINE: untouched (git diff --stat over *.zfl, *.zdl, *openapi*.yml, *asyncapi*.yml, src/test/resources/data*: empty)

S0 FIX ROUND (T-20, review-S0.md)
- SHOULD FIX T-03 clockIsFixedAtTestNow / mainClockIsSystemUtc prove nothing: resolved. Both tests are gone.
  config/ClockConfigurationTest.java:11-19 is the orders-checkout test line for line (AnnotationConfigApplicationContext,
  profile test, getBean(Clock) == TestClock.FIXED). T-08 and T-09 now assert the timestamps they set
  (FulfillmentShippingServiceTest.java:57, OrderConfirmedConsumerServiceTest.java:48, and in the IT).
- SHOULD FIX ClockConfiguration @Profile("!test") and the duplicate bean name: resolved. ClockConfiguration.java:9-14 has
  no profile. TestClockConfiguration.java:17-21 declares @Primary fixedClock() = TestClock.FIXED, as orders-checkout does.
- SHOULD FIX package-private clock() getter: resolved, removed from FulfillmentShippingServiceImpl (no clock() left in
  the service).
- NOTE FulfillmentRepositoryIntegrationTest hard-coded instant: resolved, :92 uses TestClock.NOW.
- NOTE key serdes Long vs orders' String: not resolved (out of scope, still a NOTE). It matters more now:
  PlaceOrderFlowCompletedIntegrationTest has to publish null keys because the consumers read Long keys (T-12 report).

MODEL AXIS
- NOTE  T-08 FulfillmentShippingServiceImpl.java:51-73  matches zdl:130-133 and zfl:184-188.
  - Load by orderId. On redelivery it returns the row with no save and no event (C-01 test: address, items, scheduledAt
    unchanged).
  - Otherwise it creates the row SCHEDULED. fulfillmentId is a UUIDv7 from the Clock: the test checks version 7,
    variant 2 and the ms = TestClock.NOW. scheduledAt comes from the Clock. Address and both items of C-02 are copied
    (zdl:86-104). It saves, then emits FulfillmentScheduled only (the generated FulfillmentFailed emit is gone), with the
    fields of zdl:152-158.
  - The FAILED branch is left to T-16, with the seam marked at :60.
  - Two concurrent first deliveries rely on the unique order_id constraint: the second insert fails, the binder retries,
    and the retry finds the row and is a no-op. No test covers this; it is acceptable.
- NOTE  T-10 FulfillmentShippingServiceImpl.java:75-88  matches zdl:135-140 word for word. It sets paymentCapturedAt only
  when the row is SCHEDULED and the field is null. No state change and no event. Tested on every chain in the task: C-20
  sets it, C-07 has no row, C-04, C-09 and C-22 are not SCHEDULED, and C-01 keeps its original 13:05:40.
- NOTE  T-09 / T-11 OrderConfirmedConsumerMapper.java, PaymentCapturedConsumerMapper.java  map exactly the fields of
  zdl:93-98 and zdl:100-104: orderId, customerId, address with line2/region null, 2 items, and capturedAt ISO to Instant.
  No MapStruct "Unmapped" warning on these mappers (the only warnings are on the generated core mappers, as before).
  Both adapters call one command. Their tests go through the in-memory service from the Avro payload to the stored row
  and the captured event, redelivery included.
- NOTE  T-12 the outbox NPE workaround at FulfillmentShippingServiceImpl.java:69-71 is correct as it stands.
  - It calls the 2-arg interface method with a new FulfillmentScheduledHeaders on every call. That matters because the
    generated DefaultFulfillmentShippingEventsProducer.java:51 does headers.put("spring.cloud.stream.sendto.destination",
    ...), so a shared instance would be mutated.
  - It stays harmless once zenwave-sdk 50fe7434 is released.
  - The other three call sites still use the 1-arg default, which passes null: markReadyToShip :105 and
    cancelFulfillment :126 (generated code, outside S1), and the FulfillmentFailed emit that T-16 will add. Each one NPEs
    in a Spring context.
  - The in-memory producer accepts null headers, so the unit tests of T-13, T-16 and T-18 will not show the NPE. Only
    the ITs of T-15 and T-17 would. T-18 has no IT, so markReadyToShip would ship broken.
  - For the orchestrator: add "pass new <Event>Headers()" to T-13, T-16 and T-18, or wait for the generator release
    before S2.
- NOTE  T-12 PlaceOrderFlowCompletedIntegrationTest.java:99-152  proves the fulfillment side of `end completed`.
  - An OrderConfirmed on the orders topic creates a SCHEDULED row (TestClock.NOW) and exactly one FulfillmentScheduled
    on fulfillment-shipping.fulfillment-scheduled.event.avro.v1 whose fulfillmentId matches the row.
  - The same message again publishes nothing. A later marker order proves the redelivery was consumed, and the test
    then waits 5 s more.
  - A PaymentCaptured for ORD-020 sets paymentCapturedAt and leaves the row SCHEDULED. The context is fresh: ddl-auto
    create plus data.sql leaves ORD-020 null at start.
  - OrderConfirmationSent is notifications' and outside this repository.
  - The marker argument holds because the topic has one partition: compose sets no KAFKA_NUM_PARTITIONS and the binder
    default is 1. If topics ever get more partitions, only the 5 s window is left.
- NOTE  T-12 the test name is PlaceOrderFlowCompletedIntegrationTest, as the overlay rule requires (*IntegrationTest runs
  under Failsafe and needs Docker). The sibling orders-checkout uses the same name. Only the board is stale:
  docs/tasks.md:89 `tests:` still says PlaceOrderFlowCompletedTest.
- NOTE  T-19 TransactionalOutboxIntegrationTest.java:94-118  the rollback assertions do catch an event sent before
  commit. Confirmed by running a mutant: in a git-archive copy outside the repository, scheduleFulfillment also did
  streamBridge.send("on-fulfillment-scheduled-out", event) inside the transaction, and
  mvn -q verify -Dit.test=TransactionalOutboxIntegrationTest was run.
  - The rollback test failed with "rolled back: nothing on the topic ==> expected: <true> but was: <false>".
  - The commit test failed with "expected: <1> but was: <2>".
  Why it works:
  - The test consumer uses a fresh group and auto.offset.reset=earliest, so it reads the whole topic.
  - The marker is committed after the rollback on a single-partition topic, so by the time the marker is seen, any
    earlier record has been fetched.
  - The event_publication count = 0 check means something: the commit test shows that serialized_event LIKE %orderId%
    finds the row (count 1). It would catch a registry that writes outside the transaction.
  The T-19 report's NOT CHECKED item is settled.
- Out of scope: none. No field, endpoint, event or behavior beyond zdl:93-104, 130-140 and 152-158.

STANDARDS AXIS
- NOTE  core/application/UuidV7.java  the bit layout matches orders-checkout UuidV7OrderIdGenerator. Orders puts it
  behind a port (core.outbound.ids.OrderIdGenerator) with an infrastructure adapter. Here it is a package-private static
  helper fed by the Clock, which is what T-08 asked for ("a small helper"), and it is deterministic in its timestamp
  bits in tests. Not monotonic within the same millisecond; that does not matter for a unique business key.
- NOTE  adapters/events/*ConsumerMapper.java  MapStruct mappers with INSTANCE, the style of the generated core mappers.
  The orders-checkout adapters build the input inline instead (PaymentAuthorizedConsumerService). The inputs here are
  larger (nested address and items), so a mapper is justified.
- NOTE  PlaceOrderFlowCompletedIntegrationTest.java:120-200 and TransactionalOutboxIntegrationTest.java:72-92,167-184
  repeat the same Kafka/Avro test consumer: setup, poll, awaitScheduled and scheduledFor (about 40 lines). S2 and S3 add
  two more flow ITs on other topics. A shared test helper would keep them aligned.
- NOTE  PlaceOrderFlowCompletedIntegrationTest.java:46 (201 chars) and OrderConfirmedConsumerServiceTest.java:95 (127
  chars) are javadoc lines over the 120 columns. Spotless does not catch them (formatJavadoc false). mvn spotless:check
  fails only on the generated FulfillmentStatus.java, as at S0; the files of the slice are clean.
- NOTE  commits: merge 8c22b2c ("merge T-08") has no AI-Agent/AI-Model/AI-Orchestrator trailers (AGENTS.md). All the
  other commits have them, and all are unsigned as required. docs/tasks.md:91 T-19 is still [/] at ecbad31: the
  orchestrator's done update is pending.
- NOTE  environment (not slice code): DockerComposeInitializer waits 60 s for Kafka (Wait.forListeningPort). A cold
  start went over that twice today: full run 3 and one mutant run. With the outbox ITs the full suite took about 8 min
  here (overlay: about 5 min). Worth a line in the overlay, or a longer startup timeout.

PROPOSALS: none
NOT CHECKED: the full suite with every IT green in one run. PlaceOrderFlowCompletedIntegrationTest passed only in a
  focused rerun, because a Kafka cold start timed out in the full run and two runs before that were lost to the port race
  with catalog-inventory. Not checked either: concurrent duplicate OrderConfirmed for the same orderId (unique-constraint
  path), and app startup on the default profile against docker-compose.
