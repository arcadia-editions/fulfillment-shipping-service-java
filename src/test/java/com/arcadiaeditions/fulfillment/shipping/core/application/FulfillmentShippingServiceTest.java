package com.arcadiaeditions.fulfillment.shipping.core.application;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.arcadiaeditions.fulfillment.shipping.config.*;
import com.arcadiaeditions.fulfillment.shipping.core.application.mappers.*;
import com.arcadiaeditions.fulfillment.shipping.core.domain.*;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.*;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.*;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.jpa.*;
import com.arcadiaeditions.fulfillment.shipping.infrastructure.jpa.inmemory.*;
import java.time.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Acceptance Test for FulfillmentShippingService.
 */
class FulfillmentShippingServiceTest {

    private final Logger log = LoggerFactory.getLogger(getClass());

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();
    FulfillmentShippingServiceImpl fulfillmentShippingService = context.fulfillmentShippingService();

    FulfillmentRepositoryInMemory fulfillmentRepository = context.fulfillmentRepository();

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    @Test
    void scheduleFulfillmentTest() {
        // C-02: no row yet, input from orders' ORD-002 (2 lines)
        var input = new ScheduleFulfillmentInput()
                .setOrderId("ORD-002")
                .setCustomerId("CUST-002")
                .setShippingAddress(new ShippingAddressInput()
                        .setName("Arcadia Customer 2")
                        .setLine1("2 Book Lane")
                        .setCity("Madrid")
                        .setPostalCode("28002")
                        .setCountry("ES"))
                .addItems(new FulfillmentItemInput().setSku("SKU-002").setQuantity(2))
                .addItems(new FulfillmentItemInput().setSku("SKU-003").setQuantity(1));

        var fulfillment = fulfillmentShippingService.scheduleFulfillment(input);

        assertNotNull(fulfillment.getId());
        assertEquals(FulfillmentStatus.SCHEDULED, fulfillment.getStatus());
        assertEquals("ORD-002", fulfillment.getOrderId());
        assertEquals("CUST-002", fulfillment.getCustomerId());
        assertEquals(TestClock.NOW, fulfillment.getScheduledAt());
        var uuid = java.util.UUID.fromString(fulfillment.getFulfillmentId());
        assertEquals(7, uuid.version());
        assertEquals(2, uuid.variant());
        assertEquals(TestClock.NOW.toEpochMilli(), uuid.getMostSignificantBits() >>> 16);
        assertEquals("28002", fulfillment.getShippingAddress().getPostalCode());
        assertEquals("Arcadia Customer 2", fulfillment.getShippingAddress().getName());
        assertEquals(2, fulfillment.getItems().size());
        assertEquals("SKU-002", fulfillment.getItems().get(0).getSku());
        assertEquals(2, fulfillment.getItems().get(0).getQuantity());
        assertEquals("SKU-003", fulfillment.getItems().get(1).getSku());
        assertTrue(fulfillmentRepository.findByOrderId("ORD-002").isPresent());

        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertEquals(1, events.getOnFulfillmentScheduledCapturedMessages().size());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
        var scheduled = (com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentScheduled)
                events.getOnFulfillmentScheduledCapturedMessages().get(0).getPayload();
        assertEquals(
                fulfillment.getFulfillmentId(), scheduled.getFulfillmentId().toString());
        assertEquals("ORD-002", scheduled.getOrderId().toString());
        assertEquals("CUST-002", scheduled.getCustomerId().toString());
        assertEquals(TestClock.NOW, Instant.parse(scheduled.getScheduledAt()));
    }

    @Test
    void scheduleFulfillmentFailedTest() {
        // C-23: input only, postalCode 00000 -> the stand-in rule (ADR 0002) fails it
        var input = new ScheduleFulfillmentInput()
                .setOrderId("ORD-023")
                .setCustomerId("CUST-023")
                .setShippingAddress(new ShippingAddressInput()
                        .setName("Arcadia Customer 23")
                        .setLine1("23 Book Lane")
                        .setCity("Madrid")
                        .setPostalCode("00000")
                        .setCountry("ES"))
                .addItems(new FulfillmentItemInput().setSku("SKU-002").setQuantity(1));

        var fulfillment = fulfillmentShippingService.scheduleFulfillment(input);

        assertNotNull(fulfillment.getId());
        assertEquals(FulfillmentStatus.FAILED, fulfillment.getStatus());
        assertEquals("ORD-023", fulfillment.getOrderId());
        assertEquals(TestClock.NOW, fulfillment.getFailedAt());
        assertEquals("CARRIER_UNAVAILABLE", fulfillment.getFailureReason());
        assertNull(fulfillment.getScheduledAt());
        var uuid = java.util.UUID.fromString(fulfillment.getFulfillmentId());
        assertEquals(7, uuid.version());
        assertEquals(TestClock.NOW.toEpochMilli(), uuid.getMostSignificantBits() >>> 16);
        assertEquals(
                FulfillmentStatus.FAILED,
                fulfillmentRepository.findByOrderId("ORD-023").orElseThrow().getStatus());

        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
        assertEquals(1, events.getOnFulfillmentFailedCapturedMessages().size());
        var failed = (com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentFailed)
                events.getOnFulfillmentFailedCapturedMessages().get(0).getPayload();
        assertEquals(fulfillment.getFulfillmentId(), failed.getFulfillmentId().toString());
        assertEquals("ORD-023", failed.getOrderId().toString());
        assertEquals("CARRIER_UNAVAILABLE", failed.getReason().toString());
        assertEquals(TestClock.NOW, Instant.parse(failed.getFailedAt()));

        // redelivery: unchanged, no new event
        var again = fulfillmentShippingService.scheduleFulfillment(input);
        assertEquals(fulfillment.getId(), again.getId());
        assertEquals(fulfillment.getFulfillmentId(), again.getFulfillmentId());
        assertEquals(FulfillmentStatus.FAILED, again.getStatus());
        assertEquals(1, events.getOnFulfillmentFailedCapturedMessages().size());
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
    }

    @Test
    void scheduleFulfillmentRedeliveryIsNoOpTest() {
        // C-01: Fulfillment FUL-001 already exists for ORD-001
        var before = fulfillmentRepository.findByOrderId("ORD-001").orElseThrow();
        var input = new ScheduleFulfillmentInput()
                .setOrderId("ORD-001")
                .setCustomerId("CUST-001")
                .setShippingAddress(new ShippingAddressInput()
                        .setName("Other")
                        .setLine1("x")
                        .setCity("y")
                        .setPostalCode("00000")
                        .setCountry("ES"))
                .addItems(new FulfillmentItemInput().setSku("SKU-009").setQuantity(5));

        var fulfillment = fulfillmentShippingService.scheduleFulfillment(input);

        assertEquals(before.getId(), fulfillment.getId());
        assertEquals("FUL-001", fulfillment.getFulfillmentId());
        assertEquals(FulfillmentStatus.SCHEDULED, fulfillment.getStatus());
        assertEquals("28001", fulfillment.getShippingAddress().getPostalCode());
        assertEquals(1, fulfillment.getItems().size());
        assertEquals("SKU-001", fulfillment.getItems().get(0).getSku());
        assertEquals(Instant.parse("2026-09-26T13:05:10Z"), fulfillment.getScheduledAt());
        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
    }

    private void assertNoEvents() {
        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentReadyToShipCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentCancelledCapturedMessages().isEmpty());
    }

    private void assertRecordPaymentCapturedNoOp(String orderId, FulfillmentStatus status) {
        var before = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
        var beforeCapturedAt = before.getPaymentCapturedAt();
        var input = new RecordPaymentCapturedInput()
                .setOrderId(orderId)
                .setCapturedAt(Instant.parse("2026-11-01T10:00:00Z"));

        fulfillmentShippingService.recordPaymentCaptured(input);

        var after = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(status, after.getStatus());
        assertEquals(beforeCapturedAt, after.getPaymentCapturedAt());
        assertNoEvents();
    }

    @Test
    void recordPaymentCapturedTest() {
        // C-20: SCHEDULED, capture pending
        var capturedAt = Instant.parse("2026-10-14T09:55:40Z");
        var input = new RecordPaymentCapturedInput().setOrderId("ORD-020").setCapturedAt(capturedAt);

        var result = fulfillmentShippingService.recordPaymentCaptured(input);

        assertTrue(result.isPresent());
        assertEquals(capturedAt, result.get().getPaymentCapturedAt());
        var stored = fulfillmentRepository.findByOrderId("ORD-020").orElseThrow();
        assertEquals(capturedAt, stored.getPaymentCapturedAt());
        assertEquals(FulfillmentStatus.SCHEDULED, stored.getStatus());
        assertNoEvents();
    }

    @Test
    void recordPaymentCapturedWithoutFulfillmentIsNoOpTest() {
        // C-07: no row
        var input = new RecordPaymentCapturedInput()
                .setOrderId("ORD-007")
                .setCapturedAt(Instant.parse("2026-11-01T10:00:00Z"));

        var result = fulfillmentShippingService.recordPaymentCaptured(input);

        assertTrue(result.isEmpty());
        assertTrue(fulfillmentRepository.findByOrderId("ORD-007").isEmpty());
        assertNoEvents();
    }

    @Test
    void recordPaymentCapturedNotScheduledIsNoOpTest() {
        assertRecordPaymentCapturedNoOp("ORD-004", FulfillmentStatus.FAILED); // C-04
        assertRecordPaymentCapturedNoOp("ORD-009", FulfillmentStatus.CANCELLED); // C-09
        assertRecordPaymentCapturedNoOp("ORD-022", FulfillmentStatus.READY_TO_SHIP); // C-22
    }

    @Test
    void recordPaymentCapturedRedeliveryIsNoOpTest() {
        // C-01: already set, keeps the original capturedAt
        assertRecordPaymentCapturedNoOp("ORD-001", FulfillmentStatus.SCHEDULED);
        assertEquals(
                Instant.parse("2026-09-26T13:05:40Z"),
                fulfillmentRepository.findByOrderId("ORD-001").orElseThrow().getPaymentCapturedAt());
    }

    @Test
    void markReadyToShipTest() {
        // C-01: SCHEDULED, captured
        var result = fulfillmentShippingService.markReadyToShip(1L);

        assertEquals(FulfillmentStatus.READY_TO_SHIP, result.getStatus());
        assertEquals(TestClock.NOW, result.getReadyAt());
        assertEquals("STAND-IN", result.getCarrierCode());
        assertEquals("TRK-FUL-001", result.getTrackingNumber());
        var stored = fulfillmentRepository.findById(1L).orElseThrow();
        assertEquals(FulfillmentStatus.READY_TO_SHIP, stored.getStatus());
        assertEquals(TestClock.NOW, stored.getReadyAt());
        assertEquals("STAND-IN", stored.getCarrierCode());
        assertEquals("TRK-FUL-001", stored.getTrackingNumber());
        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertEquals(1, events.getOnFulfillmentReadyToShipCapturedMessages().size());
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentCancelledCapturedMessages().isEmpty());
        var ready = (com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentReadyToShip)
                events.getOnFulfillmentReadyToShipCapturedMessages().get(0).getPayload();
        assertEquals("FUL-001", ready.getFulfillmentId().toString());
        assertEquals("ORD-001", ready.getOrderId().toString());
        assertEquals("CUST-001", ready.getCustomerId().toString());
        assertEquals("STAND-IN", ready.getCarrierCode().toString());
        assertEquals("TRK-FUL-001", ready.getTrackingNumber().toString());
        assertEquals(TestClock.NOW, Instant.parse(ready.getReadyAt()));
    }

    @Test
    void markReadyToShipWithoutCaptureIsRefusedTest() {
        // C-20: SCHEDULED, capture pending
        var ex =
                assertThrows(PaymentNotCapturedException.class, () -> fulfillmentShippingService.markReadyToShip(201L));

        assertTrue(ex.getMessage().contains("FUL-020"));
        assertTrue(ex.getMessage().contains("payment not captured"));
        var stored = fulfillmentRepository.findById(201L).orElseThrow();
        assertEquals(FulfillmentStatus.SCHEDULED, stored.getStatus());
        assertNull(stored.getReadyAt());
        assertNull(stored.getCarrierCode());
        assertNull(stored.getTrackingNumber());
        assertNoEvents();
    }

    @Test
    void markReadyToShipNotScheduledIsRefusedTest() {
        // C-22: already READY_TO_SHIP
        var before = fulfillmentRepository.findById(301L).orElseThrow();
        var beforeReadyAt = before.getReadyAt();

        assertThrows(
                FulfillmentTransitions.InvalidStateTransitionException.class,
                () -> fulfillmentShippingService.markReadyToShip(301L));

        var after = fulfillmentRepository.findById(301L).orElseThrow();
        assertEquals(FulfillmentStatus.READY_TO_SHIP, after.getStatus());
        assertEquals(beforeReadyAt, after.getReadyAt());
        assertEquals("TRK-FUL-022", after.getTrackingNumber());
        assertNoEvents();
    }

    private void assertCancelled(String orderId, String fulfillmentId, String customerId) {
        var input = new CancelFulfillmentInput().setOrderId(orderId).setReason("PAYMENT_VOIDED");

        var result = fulfillmentShippingService.cancelFulfillment(input);

        assertTrue(result.isPresent());
        var stored = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(FulfillmentStatus.CANCELLED, stored.getStatus());
        assertEquals(TestClock.NOW, stored.getCancelledAt());
        assertEquals("PAYMENT_VOIDED", stored.getCancellationReason());
        assertEquals(FulfillmentStatus.CANCELLED, result.get().getStatus());
        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertEquals(1, events.getOnFulfillmentCancelledCapturedMessages().size());
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentReadyToShipCapturedMessages().isEmpty());
        var cancelled = (com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentCancelled)
                events.getOnFulfillmentCancelledCapturedMessages().get(0).getPayload();
        assertEquals(orderId, cancelled.getOrderId().toString());
        assertEquals(fulfillmentId, cancelled.getFulfillmentId().toString());
        assertEquals(customerId, cancelled.getCustomerId().toString());
        assertEquals("PAYMENT_VOIDED", cancelled.getReason().toString());
        assertEquals(TestClock.NOW, Instant.parse(cancelled.getCancelledAt()));
    }

    private void assertCancelNoOp(String orderId, FulfillmentStatus status) {
        var before = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
        var beforeCancelledAt = before.getCancelledAt();
        var beforeReason = before.getCancellationReason();

        var result = fulfillmentShippingService.cancelFulfillment(
                new CancelFulfillmentInput().setOrderId(orderId).setReason("OTHER"));

        assertTrue(result.isEmpty());
        var after = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(status, after.getStatus());
        assertEquals(beforeCancelledAt, after.getCancelledAt());
        assertEquals(beforeReason, after.getCancellationReason());
        assertNoEvents();
    }

    @Test
    void cancelFulfillmentTest() {
        // C-21: SCHEDULED
        assertCancelled("ORD-021", "FUL-021", "CUST-021");
    }

    @Test
    void cancelFulfillmentFromReadyToShipTest() {
        // C-22: READY_TO_SHIP
        assertCancelled("ORD-022", "FUL-022", "CUST-022");
    }

    @Test
    void cancelFulfillmentWithoutFulfillmentIsNoOpTest() {
        // C-07: no row
        var result = fulfillmentShippingService.cancelFulfillment(
                new CancelFulfillmentInput().setOrderId("ORD-007").setReason("PAYMENT_VOIDED"));

        assertTrue(result.isEmpty());
        assertTrue(fulfillmentRepository.findByOrderId("ORD-007").isEmpty());
        assertNoEvents();
    }

    @Test
    void cancelFulfillmentFailedOrCancelledIsNoOpTest() {
        assertCancelNoOp("ORD-004", FulfillmentStatus.FAILED); // C-04
        assertCancelNoOp("ORD-010", FulfillmentStatus.FAILED); // C-10
        assertCancelNoOp("ORD-009", FulfillmentStatus.CANCELLED); // C-09
    }
}
