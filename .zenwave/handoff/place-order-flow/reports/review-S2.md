VERDICT: PASS
SLICE: S2   RANGE: c734b59..8822754
SUITE: mvn -q verify -Dmaven.test.failure.ignore=true (in .zenwave/work/review-S2, 21:39-21:57, EXIT 0) → 38/38 passed in one
  run, no errors, nothing flaky, no rerun.
  Surefire 24/24: ArchitectureTest 2, ClockConfigurationTest 1, FulfillmentShippingServiceTest 12,
  OrderCancelledConsumerServiceTest 2, OrderConfirmedConsumerServiceTest 2, PaymentCapturedConsumerServiceTest 2,
  StandInFulfillmentDecisionTest 2, FulfillmentRepositoryInMemoryTest 1.
  Failsafe 14/14: PlaceOrderFlowCancelledIntegrationTest 1, PlaceOrderFlowCompletedIntegrationTest 2,
  TransactionalOutboxIntegrationTest 2, StreamBindingsIntegrationTest 3, FulfillmentRepositoryIntegrationTest 6
  (updateTest included).
  No foreign stack ran during the run (docker ps before, during and after).
BASELINE: untouched (git diff --stat over *.zfl, *.zdl, *openapi*.yml, *asyncapi*.yml and src/test/resources/data*
  returns nothing)

S1 FOLLOW-UPS (review-S1.md)
- KafkaTestSupport extracted with no behavior change: resolved. KafkaTestSupport.java:38-99 keeps the old consumer setup
  as it was: fresh group prefix + UUID, earliest, String/ByteArray deserializers, specific Avro reader, 500 ms poll,
  60 s TIMEOUT, null-key KafkaAvroSerializer publish. Each test gets a new instance, which does what received.clear()
  did. One small difference: pollFor puts atMost at delay + 10 s, so the outbox rollback window
  (TransactionalOutboxIntegrationTest.java:86) is now 3 s / 13 s, not 3 s / 15 s. The condition is true on the first
  poll after the delay, so this changes nothing in practice. The Completed IT keeps 5 s / 15 s.
- 2 long javadoc lines: resolved. PlaceOrderFlowCompletedIntegrationTest.java:28-35 and
  OrderConfirmedConsumerServiceTest.java:95-98 are wrapped. No line over 120 columns in any file the range touches.
- Explicit producer headers in cancelFulfillment (T-13): resolved at FulfillmentShippingServiceImpl.java:146-148 (a new
  FulfillmentCancelledHeaders on every call). PlaceOrderFlowCancelledIntegrationTest proves it in a Spring context:
  FulfillmentCancelled reaches Kafka through the outbox with no NPE.

MODEL AXIS
- NOTE  T-13 FulfillmentShippingServiceImpl.java:127-151  matches zdl:146-149, zdl:106-110, zdl:179-187 and
  zfl:311-320.
  - It loads by orderId. With no row, FAILED or CANCELLED it returns Optional.empty(), with no save and no event.
  - From SCHEDULED or READY_TO_SHIP it sets CANCELLED, cancelledAt = clock.instant() and cancellationReason =
    input.reason, saves, and emits exactly one FulfillmentCancelled.
  - EventsMapper.java:20 maps reason from cancellationReason. Checked in EventsMapperImpl:61; the other fields map by
    name.
  - Tests cover every chain of the task:
    - C-21 (SCHEDULED) and C-22 (READY_TO_SHIP) are cancelled. The tests check the stored row, the one event and all of
      its fields against TestClock.NOW.
    - C-07 is a no-op with no row.
    - C-04, C-10 (FAILED) and C-09 (CANCELLED) are no-ops: status, cancelledAt and reason are unchanged, no event (C-09
      is the redelivery case).
  - Nothing is recomputed the way the code computes it.
- NOTE  T-14 OrderCancelledConsumerMapper.java, OrderCancelledConsumerService.java:24-26  maps orderId and reason only
  (zdl:106-110, OrderCancelled.avsc) and calls cancelFulfillment once. Checked in OrderCancelledConsumerMapperImpl:22-23.
  OrderCancelledConsumerServiceTest goes from the Avro payload through the in-memory service:
  - C-21 ends CANCELLED with PAYMENT_VOIDED and one event with its fields;
  - C-07 leaves no row and no event, and C-21 is untouched.
  It follows PaymentCapturedConsumerServiceTest line for line.
- NOTE  T-15 PlaceOrderFlowCancelledIntegrationTest.java:77-121  proves the fulfillment side of `end orderCancelled`
  after a capture failure (zfl:190-200, 311-320, 343):
  - an OrderCancelled PAYMENT_VOIDED makes a SCHEDULED Fulfillment CANCELLED, with reason and TestClock.NOW;
  - exactly one FulfillmentCancelled reaches fulfillment-shipping.fulfillment-cancelled.event.avro.v1, with the
    fulfillmentId, customerId, reason and cancelledAt of the row;
  - the same message again publishes nothing;
  - ORD-007 (C-07) publishes nothing and creates no row.
  The ordering argument holds: the order-cancelled topic has one partition, so the marker's FulfillmentCancelled proves
  the redelivery and the ORD-007 message were consumed, and the test then polls 5 s more.
  - Deviation from the task text: the test does not cancel the C-21 row. It schedules a fresh order of C-21 shape
    through OrderConfirmed (zfl:184) and cancels that one. C-09 is not used; the redelivery on CANCELLED covers its
    role.
  - This is the right choice, for a different reason than the javadoc gives (see STANDARDS). It also runs the real path
    of the slice, from FulfillmentScheduled to cancelFulfillment.
  - OrderCancelledNotificationSent, the end event itself, belongs to notifications and is outside this repository.
- NOTE  T-13..T-15: nothing out of scope. No field, endpoint, event or behavior beyond zdl:106-110, 146-149 and
  179-187.
  - markReadyToShip still uses the 1-arg producer call at FulfillmentShippingServiceImpl.java:123. This is known and
    belongs to T-18.
  - T-16 (S3) is in the range and green. It was not judged on this axis.

STANDARDS AXIS
- NOTE  FulfillmentShippingServiceImpl.java:134-137  the filter already keeps only SCHEDULED and READY_TO_SHIP, so
  FulfillmentTransitions.ensureCanCancelFulfillment (FulfillmentTransitions.java:13-15) can never throw. The rule of
  the allowed states is now written twice.
  - The sibling orders-checkout cancelOrder (OrdersCheckoutServiceImpl.java:129-134) handles the no-op state first,
    then calls ensureCan.
  - Fix: filter out only the no-op states (FAILED, CANCELLED) and keep ensureCan as the guard, or drop the call.
- NOTE  PlaceOrderFlowCancelledIntegrationTest.java:72-76  the javadoc gives the wrong reason for the fresh orderId.
  - It says "the database outlives runs and C-21 may already be CANCELLED". It does not: application-test.yml sets
    ddl-auto create and sql.init.mode always, so data.sql reloads at every context start.
  - What does outlive a run is the Kafka topic. DockerComposeInitializer.java:61 reuses a local docker-compose stack,
    and the earliest-offset consumer would then read an earlier run's FulfillmentCancelled for ORD-021.
  - The S1 test has the same wording (PlaceOrderFlowCompletedIntegrationTest "the database can outlive a run").
  - This is a misleading comment only; the code is correct.
- NOTE  OrderCancelledConsumerMapper.java:9-10  the javadoc says the same thing twice ("an Avro string
  (CharSequence)... Avro strings are CharSequence"). Otherwise the mapper matches PaymentCapturedConsumerMapper: INSTANCE,
  null-safe map(CharSequence), and the fields with no target are listed.
- NOTE  the new code follows the conventions next to it:
  - the IT name PlaceOrderFlowCancelledIntegrationTest is the same as in orders-checkout and runs under Failsafe;
  - clock.instant() is used as in the S1 code;
  - the explicit-headers comment follows the S1 pattern;
  - the in-memory vertical tests do not use Mockito.
- NOTE  KafkaTestSupport.java:79-85  byOrderId casts every received record to T unchecked. That is safe today: each
  instance subscribes to one topic. An instance that subscribes to several topics would throw ClassCastException.
- NOTE  commits: every commit in the range has the AI-Agent, AI-Model and AI-Orchestrator trailers, and all are unsigned
  (git %G? N), as AGENTS.md requires. The board at 8822754 still shows T-15 as [/] and S2 review as [ ]. Both updates
  belong to the orchestrator and are pending.
- NOTE  environment: the full suite took 18 min. The compose cold start alone took about 5.5 min (21:44:15 to 21:49:43,
  pulling images), and it is charged to the first IT class (PlaceOrderFlowCancelledIntegrationTest 673 s; the test body
  ran about 50 s). The overlay still says "about 5 minutes"; the prompt says 8-10 minutes.

PROPOSALS: none
NOT CHECKED:
  - GLOSSARY.md: AGENTS.md and the overlay point to it, but it is in neither this repository nor any sibling, so the
    terms were checked against the ZDL and ZFL only.
  - Concurrent OrderCancelled and PaymentCaptured for the same order (optimistic locking on version): no test covers
    it.
  - Kafka consumer-group interplay between cached test contexts: the Cancelled and Completed contexts both run an
    order-confirmed binding in group fulfillment_shipping. This passed here, but rebalance timing was not examined.
  - T-16 on the model axis: it belongs to the S3 review.
