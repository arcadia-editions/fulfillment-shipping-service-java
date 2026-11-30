package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.fulfillment.shipping.config.ServicesInMemoryConfig;
import com.arcadiaeditions.fulfillment.shipping.core.domain.FulfillmentStatus;
import com.arcadiaeditions.fulfillment.shipping.infrastructure.jpa.inmemory.FulfillmentRepositoryInMemory;
import com.arcadiaeditions.payments.processing.events.avro.PaymentCaptured;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * PaymentCaptured on payment-captured-event-v1 records the capture (C-20). In-memory service, no Spring context.
 */
class PaymentCapturedConsumerServiceTest {

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    PaymentCapturedConsumerService consumer = new PaymentCapturedConsumerService(context.fulfillmentShippingService());

    FulfillmentRepositoryInMemory fulfillmentRepository = context.fulfillmentRepository();

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    /**
     * C-20: ORD-020 is SCHEDULED with paymentCapturedAt unset. capturedAt is an ISO-8601 string on the Avro event.
     * The ZFL records that instant, leaves the status SCHEDULED, and emits nothing.
     */
    @Test
    void paymentCapturedForOrd020SetsPaymentCapturedAt() {
        var capturedAt = Instant.parse("2026-10-14T09:55:40Z");
        var payload = paymentCaptured("ORD-020", "2026-10-14T09:55:40Z");

        consumer.onPaymentCapturedEventV1(payload, null);

        var fulfillment = fulfillmentRepository.findByOrderId("ORD-020").orElseThrow();
        assertEquals("FUL-020", fulfillment.getFulfillmentId());
        assertEquals(FulfillmentStatus.SCHEDULED, fulfillment.getStatus());
        assertEquals(capturedAt, fulfillment.getPaymentCapturedAt());
        assertNoEvents();
    }

    /** C-07: ORD-007 has no fulfillment. The capture is a no-op and emits nothing. */
    @Test
    void paymentCapturedForOrd007DoesNothing() {
        var payload = paymentCaptured("ORD-007", "2026-11-01T10:00:00Z");

        consumer.onPaymentCapturedEventV1(payload, null);

        assertTrue(fulfillmentRepository.findByOrderId("ORD-007").isEmpty());
        var pending = fulfillmentRepository.findByOrderId("ORD-020").orElseThrow();
        assertEquals(null, pending.getPaymentCapturedAt());
        assertEquals(FulfillmentStatus.SCHEDULED, pending.getStatus());
        assertNoEvents();
    }

    private void assertNoEvents() {
        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentReadyToShipCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentCancelledCapturedMessages().isEmpty());
    }

    /** orderId and capturedAt are the fields the command reads. The other Avro fields have no target. */
    private static PaymentCaptured paymentCaptured(String orderId, String capturedAt) {
        return new PaymentCaptured(orderId, null, null, null, null, null, capturedAt);
    }
}
