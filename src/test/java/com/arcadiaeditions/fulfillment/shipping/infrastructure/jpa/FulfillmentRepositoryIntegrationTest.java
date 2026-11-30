package com.arcadiaeditions.fulfillment.shipping.infrastructure.jpa;

import com.arcadiaeditions.fulfillment.shipping.config.TestClock;
import com.arcadiaeditions.fulfillment.shipping.core.domain.*;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.jpa.FulfillmentRepository;
import jakarta.persistence.EntityManager;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class FulfillmentRepositoryIntegrationTest extends BaseRepositoryIntegrationTest {

    @Autowired
    EntityManager entityManager;

    @Autowired
    FulfillmentRepository fulfillmentRepository;

    @Test
    void findAllTest() {
        var results = fulfillmentRepository.findAll();
        Assertions.assertFalse(results.isEmpty());
    }

    @Test
    void findByIdTest() {
        var id = 1L;
        var fulfillment = fulfillmentRepository.findById(id).orElseThrow();
        Assertions.assertNotNull(fulfillment.getId());
        Assertions.assertNotNull(fulfillment.getVersion());
    }

    @Test
    void findByOrderIdTest() {
        // data.sql C-01: FUL-001, ORD-001, SCHEDULED, paymentCapturedAt set, id 1
        var captured = fulfillmentRepository.findByOrderId("ORD-001").orElseThrow();
        Assertions.assertEquals(1L, captured.getId());
        Assertions.assertEquals("FUL-001", captured.getFulfillmentId());
        Assertions.assertEquals("ORD-001", captured.getOrderId());
        Assertions.assertEquals("CUST-001", captured.getCustomerId());
        Assertions.assertEquals(FulfillmentStatus.SCHEDULED, captured.getStatus());
        Assertions.assertEquals(Instant.parse("2026-09-26T13:05:40Z"), captured.getPaymentCapturedAt());

        // data.sql C-20: FUL-020, ORD-020, SCHEDULED, capture pending, 2 items, id 1 + 4*50
        var pending = fulfillmentRepository.findByOrderId("ORD-020").orElseThrow();
        Assertions.assertEquals(201L, pending.getId());
        Assertions.assertEquals("FUL-020", pending.getFulfillmentId());
        Assertions.assertEquals("ORD-020", pending.getOrderId());
        Assertions.assertEquals("CUST-020", pending.getCustomerId());
        Assertions.assertEquals(FulfillmentStatus.SCHEDULED, pending.getStatus());
        Assertions.assertNull(pending.getPaymentCapturedAt());
        Assertions.assertEquals(2, pending.getItems().size());

        Assertions.assertTrue(fulfillmentRepository.findByOrderId("ORD-UNKNOWN").isEmpty());
    }

    @Test
    void saveTest() {
        Fulfillment fulfillment = new Fulfillment();
        fulfillment.setFulfillmentId("");
        fulfillment.setOrderId("");
        fulfillment.setCustomerId("");
        fulfillment.setStatus(FulfillmentStatus.values()[0]);
        fulfillment.setShippingAddress(new ShippingAddress());
        fulfillment.setItems(List.of(new FulfillmentItem()));
        fulfillment.setCarrierCode("");
        fulfillment.setTrackingNumber("");
        fulfillment.setScheduledAt(Instant.now());
        fulfillment.setReadyAt(Instant.now());
        fulfillment.setFailedAt(Instant.now());
        fulfillment.setFailureReason("");
        fulfillment.setPaymentCapturedAt(Instant.now());
        fulfillment.setCancelledAt(Instant.now());
        fulfillment.setCancellationReason("");

        // Persist aggregate root
        var created = fulfillmentRepository.save(fulfillment);

        // reloading to get relationships persisted by id
        entityManager.flush();
        entityManager.refresh(created);
        Assertions.assertNotNull(created.getId());
        Assertions.assertNotNull(created.getVersion());
    }

    @Test
    void updateTest() {
        var id = 1L;
        // Fixed test now from data.sql. A whole second survives PostgreSQL timestamp(6) truncation.
        var at = TestClock.NOW;
        var address = new ShippingAddress()
                .setName("n")
                .setLine1("l1")
                .setLine2("l2")
                .setCity("c")
                .setRegion("r")
                .setPostalCode("28001")
                .setCountry("ES");
        var item = new FulfillmentItem().setSku("SKU-001").setQuantity(1);
        var fulfillment = fulfillmentRepository.findById(id).orElseThrow();
        fulfillment.setFulfillmentId("");
        fulfillment.setOrderId("");
        fulfillment.setCustomerId("");
        fulfillment.setStatus(FulfillmentStatus.values()[0]);
        fulfillment.setShippingAddress(address);
        fulfillment.setItems(List.of(item));
        fulfillment.setCarrierCode("");
        fulfillment.setTrackingNumber("");
        fulfillment.setScheduledAt(at);
        fulfillment.setReadyAt(at);
        fulfillment.setFailedAt(at);
        fulfillment.setFailureReason("");
        fulfillment.setPaymentCapturedAt(at);
        fulfillment.setCancelledAt(at);
        fulfillment.setCancellationReason("");

        fulfillmentRepository.save(fulfillment);
        // JSON columns come back as new instances. ShippingAddress and FulfillmentItem have no equals.
        entityManager.flush();
        entityManager.clear();
        fulfillment = fulfillmentRepository.findById(id).orElseThrow();
        Assertions.assertEquals("", fulfillment.getFulfillmentId());
        Assertions.assertEquals("", fulfillment.getOrderId());
        Assertions.assertEquals("", fulfillment.getCustomerId());
        Assertions.assertEquals(FulfillmentStatus.values()[0], fulfillment.getStatus());
        var savedAddress = fulfillment.getShippingAddress();
        Assertions.assertEquals("n", savedAddress.getName());
        Assertions.assertEquals("l1", savedAddress.getLine1());
        Assertions.assertEquals("l2", savedAddress.getLine2());
        Assertions.assertEquals("c", savedAddress.getCity());
        Assertions.assertEquals("r", savedAddress.getRegion());
        Assertions.assertEquals("28001", savedAddress.getPostalCode());
        Assertions.assertEquals("ES", savedAddress.getCountry());
        Assertions.assertEquals(1, fulfillment.getItems().size());
        var savedItem = fulfillment.getItems().get(0);
        Assertions.assertEquals("SKU-001", savedItem.getSku());
        Assertions.assertEquals(1, savedItem.getQuantity());
        Assertions.assertEquals("", fulfillment.getCarrierCode());
        Assertions.assertEquals("", fulfillment.getTrackingNumber());
        Assertions.assertEquals(at, fulfillment.getScheduledAt());
        Assertions.assertEquals(at, fulfillment.getReadyAt());
        Assertions.assertEquals(at, fulfillment.getFailedAt());
        Assertions.assertEquals("", fulfillment.getFailureReason());
        Assertions.assertEquals(at, fulfillment.getPaymentCapturedAt());
        Assertions.assertEquals(at, fulfillment.getCancelledAt());
        Assertions.assertEquals("", fulfillment.getCancellationReason());
    }

    @Test
    void deleteTest() {
        var id = 1L;
        fulfillmentRepository.deleteById(id);
        var notFound = fulfillmentRepository.findById(id);
        Assertions.assertFalse(notFound.isPresent());
    }
}
