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

    @Test
    void recordPaymentCapturedTest() { // TODO: implement this test
    }

    @Test
    void markReadyToShipTest() { // TODO: implement this test
    }

    @Test
    void cancelFulfillmentTest() { // TODO: implement this test
    }

    /** The in-memory service reads the fixed test "now" from data.sql (T-03). Command behavior is later tasks. */
    @Test
    void clockIsFixedAtTestNow() {
        assertSame(TestClock.FIXED, fulfillmentShippingService.clock());
        assertEquals(TestClock.NOW, fulfillmentShippingService.clock().instant());
        assertEquals(TestClock.FIXED, new TestClockConfiguration().clock());
    }

    @Test
    void mainClockIsSystemUtc() {
        var clock = new ClockConfiguration().clock();
        assertEquals(ZoneOffset.UTC, clock.getZone());
        assertNotEquals(TestClock.NOW, clock.instant());
    }
}
