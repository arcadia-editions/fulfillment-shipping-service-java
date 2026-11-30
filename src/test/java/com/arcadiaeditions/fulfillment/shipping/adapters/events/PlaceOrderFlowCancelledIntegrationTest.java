package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.fulfillment.shipping.config.DockerComposeInitializer;
import com.arcadiaeditions.fulfillment.shipping.config.TestClock;
import com.arcadiaeditions.fulfillment.shipping.core.domain.FulfillmentStatus;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.jpa.FulfillmentRepository;
import com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentCancelled;
import com.arcadiaeditions.orders.checkout.events.avro.OrderCancelled;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmed;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmedItem;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmedShippingAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * place-order-flow, fulfillment side, cancelled outcomes over Kafka (ZFL 190-200, 311-320, 340-344). captureFailed:
 * OrderCancelled with reason PAYMENT_VOIDED for a SCHEDULED Fulfillment (C-21 shape) makes it CANCELLED and, after
 * commit (ADR 0003), FulfillmentCancelled lands on its topic once; the same message again publishes nothing; for an
 * order with no Fulfillment (C-07, ORD-007) nothing happens. Not transactional: the binder threads must see the
 * commits. The test starts the consumer bindings it needs; application-test.yml leaves them stopped.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
            "spring.cloud.stream.bindings.order-confirmed-event-v1-in-0.consumer.auto-startup=true",
            "spring.cloud.stream.bindings.order-cancelled-event-v1-in-0.consumer.auto-startup=true"
        })
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowCancelledIntegrationTest {

    static final String ORDER_CONFIRMED_TOPIC = "orders-checkout.order-confirmed.event.avro.v1";
    static final String ORDER_CANCELLED_TOPIC = "orders-checkout.order-cancelled.event.avro.v1";
    static final String FULFILLMENT_CANCELLED_TOPIC = "fulfillment-shipping.fulfillment-cancelled.event.avro.v1";
    static final Duration TIMEOUT = KafkaTestSupport.TIMEOUT;

    @Autowired
    FulfillmentRepository fulfillmentRepository;

    @Value("${spring.kafka.bootstrap-servers}")
    String bootstrapServers;

    @Value("${SCHEMA_REGISTRY_URL}")
    String schemaRegistryUrl;

    KafkaTestSupport kafka;

    @BeforeEach
    void setup() {
        kafka = new KafkaTestSupport(
                bootstrapServers, schemaRegistryUrl, "place-order-flow-cancelled-it-", FULFILLMENT_CANCELLED_TOPIC);
    }

    @AfterEach
    void cleanup() {
        kafka.close();
    }

    /**
     * C-21 (ORD-021, SCHEDULED, capture failed) is in data.sql, but the database outlives runs and C-21 may already
     * be CANCELLED: the test schedules a fresh C-21 shape through OrderConfirmed and cancels that one. C-07
     * (ORD-007) has no Fulfillment.
     */
    @Test
    void captureFailed() {
        String orderId = "ORD-IT-" + UUID.randomUUID();
        kafka.publish(ORDER_CONFIRMED_TOPIC, orderConfirmed(orderId));
        Awaitility.await()
                .atMost(TIMEOUT)
                .until(() -> fulfillmentRepository.findByOrderId(orderId).isPresent());
        var scheduled = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(FulfillmentStatus.SCHEDULED, scheduled.getStatus());

        var payload = orderCancelled(orderId, "PAYMENT_VOIDED");
        kafka.publish(ORDER_CANCELLED_TOPIC, payload);

        Awaitility.await().atMost(TIMEOUT).untilAsserted(() -> {
            var fulfillment = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
            assertEquals(FulfillmentStatus.CANCELLED, fulfillment.getStatus());
            assertEquals("PAYMENT_VOIDED", fulfillment.getCancellationReason());
            assertEquals(TestClock.NOW, fulfillment.getCancelledAt());
        });
        var cancelled = awaitCancelled(orderId).getFirst();
        assertEquals(scheduled.getFulfillmentId(), cancelled.getFulfillmentId().toString());
        assertEquals("CUST-021", cancelled.getCustomerId().toString());
        assertEquals("PAYMENT_VOIDED", cancelled.getReason().toString());
        assertEquals(TestClock.NOW, Instant.parse(cancelled.getCancelledAt()));

        // redelivery and C-07, then a marker: a later cancellation on the same partition-ordered topic proves the
        // earlier messages were consumed; then wait a bounded time and look for extra events.
        kafka.publish(ORDER_CANCELLED_TOPIC, payload);
        kafka.publish(ORDER_CANCELLED_TOPIC, orderCancelled("ORD-007", "PAYMENT_VOIDED"));
        String markerOrderId = "ORD-IT-" + UUID.randomUUID();
        kafka.publish(ORDER_CONFIRMED_TOPIC, orderConfirmed(markerOrderId));
        Awaitility.await()
                .atMost(TIMEOUT)
                .until(() -> fulfillmentRepository.findByOrderId(markerOrderId).isPresent());
        kafka.publish(ORDER_CANCELLED_TOPIC, orderCancelled(markerOrderId, "PAYMENT_VOIDED"));
        awaitCancelled(markerOrderId);
        kafka.pollFor(Duration.ofSeconds(5));

        assertEquals(
                1, kafka.byOrderId(orderId, FulfillmentCancelled::getOrderId).size(), "redelivery publishes nothing");
        assertTrue(
                kafka.byOrderId("ORD-007", FulfillmentCancelled::getOrderId).isEmpty(),
                "no Fulfillment: nothing published");
        assertTrue(fulfillmentRepository.findByOrderId("ORD-007").isEmpty());
    }

    private List<FulfillmentCancelled> awaitCancelled(String orderId) {
        return kafka.awaitByOrderId(orderId, FulfillmentCancelled::getOrderId);
    }

    /** C-21 shape (customer CUST-021, SKU-002 x1) with a fresh orderId. */
    private static OrderConfirmed orderConfirmed(String orderId) {
        var address = new OrderConfirmedShippingAddress(
                "Arcadia Customer 21", "21 Book Lane", null, "Madrid", null, "28021", "ES");
        return new OrderConfirmed(
                orderId, 0, "CUST-021", "2026-10-14T09:55:16Z", List.of(new OrderConfirmedItem("SKU-002", 1)), address);
    }

    private static OrderCancelled orderCancelled(String orderId, String reason) {
        return new OrderCancelled(orderId, null, null, null, reason, null);
    }
}
