package com.arcadiaeditions.fulfillment.shipping.infrastructure.jpa.inmemory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.fulfillment.shipping.config.ServicesInMemoryConfig;
import com.arcadiaeditions.fulfillment.shipping.core.domain.FulfillmentStatus;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.jpa.FulfillmentRepository;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * In-memory twin of {@code FulfillmentRepository.findByOrderId}. Loads the same JSON fixtures the service tests use
 * (data/jpa/Fulfillment, mirrors of data.sql C-01 and C-20).
 */
class FulfillmentRepositoryInMemoryTest {

    private final ServicesInMemoryConfig context = new ServicesInMemoryConfig();

    private FulfillmentRepository fulfillmentRepository;

    @BeforeEach
    void setUp() {
        context.reloadTestData();
        fulfillmentRepository = context.fulfillmentRepository();
    }

    @Test
    void findByOrderIdReturnsTheFixtureOrEmpty() {
        // data/jpa/Fulfillment/1.json, C-01: ORD-001 SCHEDULED, payment captured, id 1
        var captured = fulfillmentRepository.findByOrderId("ORD-001").orElseThrow();
        assertEquals("ORD-001", captured.getOrderId());
        assertEquals("FUL-001", captured.getFulfillmentId());
        assertEquals(FulfillmentStatus.SCHEDULED, captured.getStatus());
        assertEquals("CUST-001", captured.getCustomerId());
        assertEquals(Instant.parse("2026-09-26T13:05:40Z"), captured.getPaymentCapturedAt());
        assertEquals(1L, captured.getId());

        // data/jpa/Fulfillment/5.json, C-20: ORD-020 SCHEDULED, capture pending, 2 items, id 201
        var pending = fulfillmentRepository.findByOrderId("ORD-020").orElseThrow();
        assertEquals("ORD-020", pending.getOrderId());
        assertEquals("FUL-020", pending.getFulfillmentId());
        assertEquals(FulfillmentStatus.SCHEDULED, pending.getStatus());
        assertEquals("CUST-020", pending.getCustomerId());
        assertNull(pending.getPaymentCapturedAt());
        assertEquals(2, pending.getItems().size());
        assertEquals(201L, pending.getId());

        assertTrue(fulfillmentRepository.findByOrderId("ORD-UNKNOWN").isEmpty());
    }
}
