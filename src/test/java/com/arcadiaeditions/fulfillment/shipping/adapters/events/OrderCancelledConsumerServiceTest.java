package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.fulfillment.shipping.config.ServicesInMemoryConfig;
import com.arcadiaeditions.fulfillment.shipping.config.TestClock;
import com.arcadiaeditions.fulfillment.shipping.core.domain.FulfillmentStatus;
import com.arcadiaeditions.fulfillment.shipping.infrastructure.jpa.inmemory.FulfillmentRepositoryInMemory;
import com.arcadiaeditions.orders.checkout.events.avro.OrderCancelled;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * OrderCancelled on order-cancelled-event-v1 cancels fulfillment (C-21). In-memory service, no Spring context.
 */
class OrderCancelledConsumerServiceTest {

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    OrderCancelledConsumerService consumer = new OrderCancelledConsumerService(context.fulfillmentShippingService());

    FulfillmentRepositoryInMemory fulfillmentRepository = context.fulfillmentRepository();

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    /**
     * C-21: ORD-021 is SCHEDULED. reason PAYMENT_VOIDED is OrderCancelled.reason (A-03).
     * The ZFL cancel outcome persists CANCELLED and emits only FulfillmentCancelled.
     */
    @Test
    void orderCancelledForOrd021CancelsFulfillment() {
        var payload = orderCancelled("ORD-021", "PAYMENT_VOIDED");

        consumer.onOrderCancelledEventV1(payload, null);

        var fulfillment = fulfillmentRepository.findByOrderId("ORD-021").orElseThrow();
        assertEquals("FUL-021", fulfillment.getFulfillmentId());
        assertEquals("CUST-021", fulfillment.getCustomerId());
        assertEquals(FulfillmentStatus.CANCELLED, fulfillment.getStatus());
        assertEquals("PAYMENT_VOIDED", fulfillment.getCancellationReason());
        assertEquals(TestClock.NOW, fulfillment.getCancelledAt());

        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();
        assertEquals(1, events.getOnFulfillmentCancelledCapturedMessages().size());
        assertTrue(events.getOnFulfillmentScheduledCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
        assertTrue(events.getOnFulfillmentReadyToShipCapturedMessages().isEmpty());
        var cancelled = (com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentCancelled)
                events.getOnFulfillmentCancelledCapturedMessages().get(0).getPayload();
        assertEquals("ORD-021", cancelled.getOrderId().toString());
        assertEquals("FUL-021", cancelled.getFulfillmentId().toString());
        assertEquals("CUST-021", cancelled.getCustomerId().toString());
        assertEquals("PAYMENT_VOIDED", cancelled.getReason().toString());
        assertEquals(TestClock.NOW, Instant.parse(cancelled.getCancelledAt()));
    }

    /** C-07: ORD-007 has no fulfillment. The cancellation is a no-op and emits nothing. */
    @Test
    void orderCancelledForOrd007DoesNothing() {
        var payload = orderCancelled("ORD-007", "PAYMENT_VOIDED");

        consumer.onOrderCancelledEventV1(payload, null);

        assertTrue(fulfillmentRepository.findByOrderId("ORD-007").isEmpty());
        var pending = fulfillmentRepository.findByOrderId("ORD-021").orElseThrow();
        assertEquals(null, pending.getCancellationReason());
        assertEquals(null, pending.getCancelledAt());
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

    /** orderId and reason are the fields the command reads. The other Avro fields have no target. */
    private static OrderCancelled orderCancelled(String orderId, String reason) {
        return new OrderCancelled(orderId, null, null, null, reason, null);
    }
}
