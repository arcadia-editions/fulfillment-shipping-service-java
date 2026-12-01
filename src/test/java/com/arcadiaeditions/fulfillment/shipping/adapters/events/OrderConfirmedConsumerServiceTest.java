package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.fulfillment.shipping.config.ServicesInMemoryConfig;
import com.arcadiaeditions.fulfillment.shipping.config.TestClock;
import com.arcadiaeditions.fulfillment.shipping.core.domain.FulfillmentStatus;
import com.arcadiaeditions.fulfillment.shipping.infrastructure.jpa.inmemory.FulfillmentRepositoryInMemory;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmed;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmedItem;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmedShippingAddress;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * OrderConfirmed on order-confirmed-event-v1 schedules fulfillment (C-02). In-memory service, no Spring context.
 */
class OrderConfirmedConsumerServiceTest {

    ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    OrderConfirmedConsumerService consumer = new OrderConfirmedConsumerService(context.fulfillmentShippingService());

    FulfillmentRepositoryInMemory fulfillmentRepository = context.fulfillmentRepository();

    @BeforeEach
    void setUp() {
        context.reloadTestData();
    }

    /**
     * C-02: ORD-002, CUST-002, SKU-002x2 + SKU-003x1, shipping address from orders' ORD-002. No fulfillment row yet.
     * The ZFL scheduled outcome persists SCHEDULED and emits only FulfillmentScheduled.
     */
    @Test
    void orderConfirmedForOrd002SchedulesFulfillment() {
        var payload = orderConfirmedOrd002();

        consumer.onOrderConfirmedEventV1(payload, null);

        var fulfillment = fulfillmentRepository.findByOrderId("ORD-002").orElseThrow();
        assertEquals(FulfillmentStatus.SCHEDULED, fulfillment.getStatus());
        assertEquals("ORD-002", fulfillment.getOrderId());
        assertEquals("CUST-002", fulfillment.getCustomerId());
        assertEquals(TestClock.NOW, fulfillment.getScheduledAt());
        assertEquals("Arcadia Customer 2", fulfillment.getShippingAddress().getName());
        assertEquals("2 Book Lane", fulfillment.getShippingAddress().getLine1());
        assertEquals(null, fulfillment.getShippingAddress().getLine2());
        assertEquals("Madrid", fulfillment.getShippingAddress().getCity());
        assertEquals(null, fulfillment.getShippingAddress().getRegion());
        assertEquals("28002", fulfillment.getShippingAddress().getPostalCode());
        assertEquals("ES", fulfillment.getShippingAddress().getCountry());
        assertEquals(2, fulfillment.getItems().size());
        assertEquals("SKU-002", fulfillment.getItems().get(0).getSku());
        assertEquals(2, fulfillment.getItems().get(0).getQuantity());
        assertEquals("SKU-003", fulfillment.getItems().get(1).getSku());
        assertEquals(1, fulfillment.getItems().get(1).getQuantity());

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

    /** Same C-02 OrderConfirmed delivered again: the existing fulfillment is unchanged and nothing else is emitted. */
    @Test
    void orderConfirmedRedeliveryIsNoOp() {
        var payload = orderConfirmedOrd002();

        consumer.onOrderConfirmedEventV1(payload, null);
        var saved = fulfillmentRepository.findByOrderId("ORD-002").orElseThrow();
        var events = context.getEventsProducerInMemoryContext().fulfillmentShippingEventsProducer();

        consumer.onOrderConfirmedEventV1(payload, null);

        var again = fulfillmentRepository.findByOrderId("ORD-002").orElseThrow();
        assertEquals(saved.getId(), again.getId());
        assertEquals(saved.getFulfillmentId(), again.getFulfillmentId());
        assertEquals(FulfillmentStatus.SCHEDULED, again.getStatus());
        assertEquals("28002", again.getShippingAddress().getPostalCode());
        assertEquals(2, again.getItems().size());
        assertEquals(1, events.getOnFulfillmentScheduledCapturedMessages().size());
        assertTrue(events.getOnFulfillmentFailedCapturedMessages().isEmpty());
    }

    /**
     * C-02 input from orders' ORD-002 (data.sql). version and confirmedAt are on the event and have no fulfillment
     * target.
     */
    private static OrderConfirmed orderConfirmedOrd002() {
        var address = new OrderConfirmedShippingAddress(
                "Arcadia Customer 2", "2 Book Lane", null, "Madrid", null, "28002", "ES");
        return new OrderConfirmed(
                "ORD-002",
                0,
                "CUST-002",
                "2026-10-14T10:00:00Z",
                List.of(new OrderConfirmedItem("SKU-002", 2), new OrderConfirmedItem("SKU-003", 1)),
                address);
    }
}
