VERDICT: PASS     (S3 as a whole: T-16 and T-17, with T-22's changes; S4/T-18 and T-21 not regressed)
SLICE: S3 fix round   RANGE: 63a4238..ef25305 (T-22 = 20db155, merged ef25305)
REVIEWER: claude-opus (implementer of T-22: grok-4.7)
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S3fix, 01:02:30-01:12:53, about 10.5 min,
  EXIT 0) → 41/41 green on the first run, nothing flaky, no rerun.
  Surefire 26/26: ArchitectureTest 2, ClockConfigurationTest 1, FulfillmentShippingServiceTest 14,
  OrderCancelledConsumerServiceTest 2, OrderConfirmedConsumerServiceTest 2, PaymentCapturedConsumerServiceTest 2,
  StandInFulfillmentDecisionTest 2, FulfillmentRepositoryInMemoryTest 1.
  Failsafe 15/15: PlaceOrderFlowCancelledIntegrationTest 2, PlaceOrderFlowCompletedIntegrationTest 2,
  TransactionalOutboxIntegrationTest 2, StreamBindingsIntegrationTest 3, FulfillmentRepositoryIntegrationTest 6.
  - Our compose stack started from cold on 5832/9492/8481/2581 (log 01:06:24) while another project's stack ran on
    5632/9292/8281/2381. Ready at 01:10:32. Later contexts reused it ("already running from TestContainers").
  - I stopped no containers. Testcontainers removed our stack at the end. The other project's stack is still up.
BASELINE: untouched. git diff --stat 63a4238..ef25305 over *.zfl, *.zdl, *openapi*.yml, *asyncapi*.yml and
  src/test/resources/data* returns nothing.
  - arcadia-editions-architecture: place-order-flow.zfl has no diff against baseline/place-order-flow-5.
  - The *-api repos: no *.zdl diff against release/service-all/v0.2.0.

PREVIOUS FINDINGS (review-S3S4.md)
- FIX FIRST T-17 empty-list assertion: resolved.
  - PlaceOrderFlowCancelledIntegrationTest.java:178-180 now calls
    `scheduledKafka.awaitByOrderId(markerOrderId, FulfillmentScheduled::getOrderId)` before the isEmpty check at
    :192-196.
  - Confirmed in this run's log. Consumer `place-order-flow-failed-sched-it-8daeef63...` logged
    "Adding newly assigned partitions: [fulfillment-shipping.fulfillment-scheduled.event.avro.v1-0]" and "Resetting
    offset ... offset=0". It fetched until the marker's event arrived, and then it left the group.
  - The check is sound. The topic has one partition (the compose sets no num.partitions, and only `-0` was
    assigned). Any FulfillmentScheduled for the failed order would come from the failed order's transaction. That
    transaction committed before the marker was published, because its FulfillmentFailed is awaited at :158. So
    reading the marker means everything before it was read.
- SHOULD FIX producer headers and their comments: resolved.
  - FulfillmentShippingServiceImpl.java:77, 85, 127 and 150 now call the generated one-argument overloads, and the
    four misleading comments are gone. No `Headers()` remains under src/main.
  - The generated FulfillmentShippingEventsProducer default passes null. In
    DefaultFulfillmentShippingEventsProducer.onFulfillmentFailed, a null headers value becomes an empty map before the
    binding is put (the other three methods are the same).
  - TransactionalOutboxIntegrationTest and both flow ITs are green on Kafka.
- SHOULD FIX 223-column javadoc: resolved. PlaceOrderFlowCompletedIntegrationTest.java:73-76 is wrapped like the
  Cancelled IT javadoc. No added line in the range is over 120 columns (checked over the diff).
- NOTE T-18 refusal test asserted RuntimeException: resolved. FulfillmentShippingServiceTest.java:260-261 now
  asserts PaymentNotCapturedException, and the message checks stay.
- NOTE PaymentNotCapturedException in core.application, not core.inbound: not resolved, and T-22 was not asked to
  change it. It stays a NOTE. It matters only when an adapter needs to catch the exception.
- NOTE Schema Registry startup timeout: resolved. DockerComposeInitializer.java:69 is
  `Wait.forHttp("/subjects").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3))`.
  - In this run, the schema-registry container started at 01:09:23 and the stack was ready at 01:10:32. That is
    about 69 s, just past the old 60 s default. Very likely the new timeout is what kept this run green
    (UNCONFIRMED: the log does not show when each wait began).
- NOTE T-21 the exported-port log line still prints the socat ambassador port: not resolved and not in T-22's scope.
  DockerComposeInitializer.java:94-95 logged 33274/33275/33276 in this run. The NOTE stays.
- NOTE ServicesInMemoryConfig.java:25 fully qualified StandInFulfillmentDecision: not resolved and not in scope.
  This is minor; the NOTE stays.

MODEL AXIS

S3 (path: OrderConfirmed > scheduleFulfillment[FulfillmentFailed] > ... > OrderCancelled > cancelFulfillment (no-op))
- NOTE  T-16 FulfillmentShippingServiceImpl.java:57-87 is unchanged in behavior. Only the producer call form changed.
  - It still matches zdl:130-133, zdl:160-167, zfl:184-188 and ADR 0002. Redelivery comes first. FAILED gets a
    UUIDv7, failedAt from the Clock and failureReason from the port. Exactly one FulfillmentFailed is emitted and no
    FulfillmentScheduled.
  - FulfillmentShippingServiceTest#scheduleFulfillmentFailedTest is green.
- NOTE  T-17 PlaceOrderFlowCancelledIntegrationTest#fulfillmentFailed now proves every clause of the task and of
  zfl:178-188, 236-252 and 311-320 on Kafka:
  - FAILED with CARRIER_UNAVAILABLE at TestClock.NOW;
  - exactly one FulfillmentFailed with the right fields;
  - no FulfillmentScheduled, now on a consumer shown to have read past the point where one could appear;
  - the OrderCancelled that follows leaves the row FAILED with cancelledAt null, and no FulfillmentCancelled is
    published.
- NOTE  T-22 did nothing out of scope.
  - The T-22 commit (20db155) touches only the five files its board line names.
  - It adds no field, endpoint, event, channel or behavior.
  - The one extra is `withStartupTimeout(3 min)` on the other services' `Wait.forListeningPort()` too
    (DockerComposeInitializer.java:71-74). This is test-only, has the same intent and does no harm.
- NOTE  S4/T-18 is not regressed. markReadyToShip (FulfillmentShippingServiceImpl.java:104-129) changed only its
  producer call. All three markReadyToShip unit tests are green.
- NOTE  T-21 is not regressed. The test ports and env exports are unchanged, and the stack came up on the ADR 0004
  ports next to a foreign +200 stack, with no bind error.

STANDARDS AXIS
- NOTE  PlaceOrderFlowCancelledIntegrationTest.java:178-179: the comment explains why the await is there, in the
  style of the comments around it. Fine.
- NOTE  FulfillmentShippingServiceImpl now calls the producer the way the sibling orders-checkout and the reference
  modulith do (one-argument overloads).
- NOTE  Commits:
  - 20db155 has AI-Agent grok, AI-Model grok-4.7 and AI-Orchestrator claude-code, and is unsigned (%G? N).
  - The orchestrator commits 5ab3655, 6f42c89 and ef25305 have the trailers and are unsigned.
  - Only the orchestrator's commits change docs/tasks.md, as AGENTS.md requires.
  - The board at ef25305 still shows T-22 [/] and S3 review [ ]. These updates belong to the orchestrator.
- NOTE  Environment: the full suite took about 10.5 min. A cold compose start next to another stack took about 4 min
  of that. The overlay says "about 5 minutes", and the last review measured 7 min.

PROPOSALS: none
NOT CHECKED:
  - GLOSSARY.md: it is in neither this repository nor any sibling (as in S2 and S3S4), so the terms were checked
    against the ZDL and ZFL only.
  - markReadyToShip against JPA and the outbox: it still has no IT (as before). Only the in-memory test covers the
    refusal rollback.
  - Exactly when each Testcontainers wait began: not in the log. This is why the claim that the 3-minute timeout
    absorbed this run's slow Schema Registry is UNCONFIRMED.
