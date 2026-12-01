# Exit check: place-order-flow (FulfillmentShipping)

checkout: .zenwave/work/exit-check, afk/place-order-flow at ef25305 (read-only)
mode: zenwave-tasks-from-code-and-models CHECK
ZFL = ../arcadia-editions-architecture/business-flows/place-order-flow.zfl; ZDL = ../fulfillment-shipping-api/domain-model.zdl
Paths below: main = src/main/java/com/arcadiaeditions/fulfillment/shipping/, test = src/test/java/com/arcadiaeditions/fulfillment/shipping/

## Checks run
- lint: `lint-zdl.sh --strict domain-model.zdl` -> OK, exit 0
- staleness: packaged service-all 0.2.0 vs working copy (domain-model.zdl, openapi.yml, asyncapi.yml, asyncapi-client.yml) -> identical
- identities: ZFL zfl:27-32 `@zdl` resolves; scheduleFulfillment, recordPaymentCaptured, cancelFulfillment exist (zdl:133, 140, 149); FulfillmentScheduled / FulfillmentFailed / FulfillmentCancelled exist (zdl:153, 161, 181); `@compensates(scheduleFulfillment)` (zfl:316) names a command
- `mvn -q -DskipTests test-compile` -> exit 0 (main + tests compile)
- TODO markers in src/main: none
- approved test data (data.sql, data/jpa/Fulfillment/*.json) unchanged since baseline cb6c2de; only application-test.yml changed (T-21, config)
- full suite not run (reviewer's job)

## Commands
| Model | Implemented | Tested |
|---|---|---|
| scheduleFulfillment, zfl:184-188, zdl:130-133 (redelivery no-op, SCHEDULED/FAILED, one event) | main core/application/FulfillmentShippingServiceImpl.java:57-87 (redelivery :62-65; decision ADR 0002 :67; UUIDv7 :69; FAILED :70-79; SCHEDULED :80-86) | test core/application/FulfillmentShippingServiceTest.java:37 (SCHEDULED, C-02), :83 (FAILED + redelivery, C-23), :131 (redelivery, C-01); infrastructure/decision/StandInFulfillmentDecisionTest.java:12,19 |
| recordPaymentCaptured, zfl:219-221, zdl:135-140 (no state change, no event; no-op none / not SCHEDULED / already set) | FulfillmentShippingServiceImpl.java:89-102 | FulfillmentShippingServiceTest.java:183 (C-20), :199 (C-07), :213 (C-04/C-09/C-22), :220 (C-01) |
| markReadyToShip, zdl:142-144, zfl:54-56/216-217 (outside flow command list; refused until capture) | FulfillmentShippingServiceImpl.java:104-129 (guard :111, refusal :113-115 PaymentNotCapturedException, stand-in carrier :119-120); no inbound adapter (P-01 rejected, ADR 0002) | FulfillmentShippingServiceTest.java:229 (C-01), :258 (refused, C-20), :274 (not SCHEDULED, C-22) |
| cancelFulfillment, zfl:316-320, zdl:146-149 (no-op none / FAILED / CANCELLED) | FulfillmentShippingServiceImpl.java:131-153 | FulfillmentShippingServiceTest.java:332 (C-21), :338 (C-22), :344 (C-07), :355 (C-04/C-10/C-09) |

## Events (produced, via outbox ADR 0003)
| Event | Mapper / emit | Binding (application.yml) | Tested |
|---|---|---|---|
| FulfillmentScheduled zdl:152-158 | core/application/mappers/EventsMapper.java:14; Impl:84-85 | on-fulfillment-scheduled-out :76-77 | ServiceTest:70-79; adapters/events/PlaceOrderFlowCompletedIntegrationTest.java:78; TransactionalOutboxIntegrationTest.java:72,92 |
| FulfillmentFailed zdl:160-167 | EventsMapper.java:17-18 (reason <- failureReason); Impl:76-77 | on-fulfillment-failed-out :79-80 | ServiceTest:111-119; PlaceOrderFlowCancelledIntegrationTest.java:144 |
| FulfillmentReadyToShip zdl:169-177 | EventsMapper.java:24; Impl:126-127 | on-fulfillment-ready-to-ship-out :82-83 | ServiceTest:242-254; config/StreamBindingsIntegrationTest.java:40 (binding only) |
| FulfillmentCancelled zdl:179-187 | EventsMapper.java:20-21 (reason <- cancellationReason); Impl:147-151 | on-fulfillment-cancelled-out :85-86 | ServiceTest:301-312; PlaceOrderFlowCancelledIntegrationTest.java:93 |

## Listeners (consumed, @asyncapi)
| Listener | Implemented | Binding | Tested |
|---|---|---|---|
| OrderConfirmed -> scheduleFulfillment, zfl:184, zdl:131 | adapters/events/OrderConfirmedConsumerService.java:154-155, OrderConfirmedConsumerMapper.java:125 | order-confirmed-event-v1-in-0 application.yml:63-65 | OrderConfirmedConsumerServiceTest.java:39,76; PlaceOrderFlowCompletedIntegrationTest.java:78; StreamBindingsIntegrationTest.java:33,49 |
| PaymentCaptured -> recordPaymentCaptured, zfl:219, zdl:139 | PaymentCapturedConsumerService.java:209-210, PaymentCapturedConsumerMapper.java:175-184 (capturedAt ISO -> Instant) | payment-captured-event-v1-in-0 :71-73 | PaymentCapturedConsumerServiceTest.java:35,50; PlaceOrderFlowCompletedIntegrationTest.java:113 |
| OrderCancelled -> cancelFulfillment, zfl:317, zdl:147 | OrderCancelledConsumerService.java:105-106, OrderCancelledConsumerMapper.java:75 | order-cancelled-event-v1-in-0 :67-69 | OrderCancelledConsumerServiceTest.java:36,64; PlaceOrderFlowCancelledIntegrationTest.java:93,144 |

## States and transitions (zdl:55, 86-91)
- SCHEDULED (initial) / FAILED: create in scheduleFulfillment (`@transition(to: [SCHEDULED, FAILED])`), Impl:70-81
- SCHEDULED -> READY_TO_SHIP: core/domain/FulfillmentTransitions.java:174-176, Impl:111-117
- SCHEDULED | READY_TO_SHIP -> CANCELLED: FulfillmentTransitions.java:178-180, Impl:138-144
- correlation by orderId (unique, zdl:58): core/outbound/jpa/FulfillmentRepository.java:309; infrastructure/jpa/FulfillmentRepositoryIntegrationTest.java:36
- clock (scheduledAt/failedAt/readyAt/cancelledAt): config/ClockConfiguration.java, test config/ClockConfigurationTest.java

## Flow outcomes (fulfillment side)
| Outcome / path | Tested |
|---|---|
| completed (S1): OrderConfirmed > scheduleFulfillment[FulfillmentScheduled] > ... PaymentCaptured > recordPaymentCaptured, zfl:184-221, 341 | PlaceOrderFlowCompletedIntegrationTest.java:78, :113 |
| orderCancelled, capture failed (S2): OrderCancelled > cancelFulfillment > FulfillmentCancelled, zfl:190-200, 311-320, 343 | PlaceOrderFlowCancelledIntegrationTest.java:93 |
| orderCancelled, fulfillment failed (S3): scheduleFulfillment[FulfillmentFailed] ... OrderCancelled > cancelFulfillment no-op, zfl:178-188, 236-252, 311-320 | PlaceOrderFlowCancelledIntegrationTest.java:144 |
| orderCancelled by decline / retries exhausted / expiry; stockGone; notificationFailed | no Fulfillment exists (never confirmed) -> cancelFulfillment no-op, covered by C-07 tests (ServiceTest:344, OrderCancelledConsumerServiceTest:64, CancelledIT:93 ORD-007); other contexts' steps out of scope |
| warehouse ready to ship (S4, zfl:54, 216) | ServiceTest:229, :258, :274 |

## Notes (not gaps)
- Board bookkeeping: docs/tasks.md:153 T-22 still `[/]` and S3 `review: [ ]` (docs/tasks.md:138), although ef25305 is "merge T-22" and its items are in the code (one-argument producer calls Impl:77/85/127/150; PaymentNotCapturedException assertion ServiceTest:261; scheduledKafka marker CancelledIT:180). Orchestrator should mark T-22 [x] and get the S3 fix round re-reviewed.
- FulfillmentReadyToShip has no Kafka-level test (binding config only); markReadyToShip is outside the flow's commands and has no adapter (P-01 rejected), so accepted.
- markReadyToShip on an unknown id throws NoSuchElementException (Impl:124); no inbound adapter, so no HTTP mapping needed.
- GLOSSARY.md missing (accepted). MapStruct unmapped-target warnings not collected (quiet compile); fields set in code.

## GAPS
no gaps
