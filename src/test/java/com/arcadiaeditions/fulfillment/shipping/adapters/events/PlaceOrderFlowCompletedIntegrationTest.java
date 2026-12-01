package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.arcadiaeditions.fulfillment.shipping.config.DockerComposeInitializer;
import com.arcadiaeditions.fulfillment.shipping.config.TestClock;
import com.arcadiaeditions.fulfillment.shipping.core.domain.FulfillmentStatus;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.jpa.FulfillmentRepository;
import com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentScheduled;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmed;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmedItem;
import com.arcadiaeditions.orders.checkout.events.avro.OrderConfirmedShippingAddress;
import com.arcadiaeditions.payments.processing.events.avro.PaymentCaptured;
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
 * place-order-flow, fulfillment side, over Kafka (ZFL 178-221, 340-342). OrderConfirmed (ORD-002 shape, C-02) on its
 * topic creates a SCHEDULED Fulfillment and, after commit (ADR 0003), FulfillmentScheduled lands on its topic once;
 * the same message again publishes nothing. PaymentCaptured for ORD-020 (C-20) sets paymentCapturedAt. Confluent wire
 * format: the test writes with KafkaAvroSerializer and reads with KafkaAvroDeserializer against the compose Schema
 * Registry (KafkaTestSupport); no record key, as the StreamBridge producers send none (the consumers read Long
 * keys). Not transactional: the binder threads must see the commits. The test starts the two consumer bindings that
 * application-test.yml leaves stopped.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
            "spring.cloud.stream.bindings.order-confirmed-event-v1-in-0.consumer.auto-startup=true",
            "spring.cloud.stream.bindings.payment-captured-event-v1-in-0.consumer.auto-startup=true"
        })
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class PlaceOrderFlowCompletedIntegrationTest {

    static final String ORDER_CONFIRMED_TOPIC = "orders-checkout.order-confirmed.event.avro.v1";
    static final String PAYMENT_CAPTURED_TOPIC = "payments-processing.payment-captured.event.avro.v1";
    static final String FULFILLMENT_SCHEDULED_TOPIC = "fulfillment-shipping.fulfillment-scheduled.event.avro.v1";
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
                bootstrapServers, schemaRegistryUrl, "place-order-flow-completed-it-", FULFILLMENT_SCHEDULED_TOPIC);
    }

    @AfterEach
    void cleanup() {
        kafka.close();
    }

    /**
     * C-02 shape with a fresh orderId: data.sql has no ORD-002 row, and the Kafka topic outlives runs: a fresh
     * consumer group reads it from earliest, so a fresh orderId keeps earlier runs' events out of the assertions.
     */
    @Test
    void orderConfirmedSchedulesFulfillmentAndPublishesFulfillmentScheduledOnce() {
        String orderId = "ORD-IT-" + UUID.randomUUID();
        var payload = orderConfirmed(orderId);

        publish(ORDER_CONFIRMED_TOPIC, payload);

        Awaitility.await()
                .atMost(TIMEOUT)
                .until(() -> fulfillmentRepository.findByOrderId(orderId).isPresent());
        var fulfillment = fulfillmentRepository.findByOrderId(orderId).orElseThrow();
        assertEquals(FulfillmentStatus.SCHEDULED, fulfillment.getStatus());
        assertEquals(TestClock.NOW, fulfillment.getScheduledAt());
        assertEquals("CUST-002", fulfillment.getCustomerId());

        var scheduled = awaitScheduled(orderId).getFirst();
        assertEquals(
                fulfillment.getFulfillmentId(), scheduled.getFulfillmentId().toString());
        assertEquals("CUST-002", scheduled.getCustomerId().toString());
        assertEquals(TestClock.NOW, Instant.parse(scheduled.getScheduledAt()));

        // redelivery: no-op. A later message on the same partition-ordered topic proves it was consumed; then wait
        // a bounded time and look for a second event.
        publish(ORDER_CONFIRMED_TOPIC, payload);
        String markerOrderId = "ORD-IT-" + UUID.randomUUID();
        publish(ORDER_CONFIRMED_TOPIC, orderConfirmed(markerOrderId));
        awaitScheduled(markerOrderId);
        kafka.pollFor(Duration.ofSeconds(5));
        assertEquals(1, scheduledFor(orderId).size(), "redelivery must publish nothing");
        assertEquals(
                fulfillment.getId(),
                fulfillmentRepository.findByOrderId(orderId).orElseThrow().getId());
    }

    /** C-20: ORD-020 SCHEDULED, capture pending. */
    @Test
    void paymentCapturedSetsPaymentCapturedAt() {
        var capturedAt = Instant.parse("2026-10-14T09:55:40Z");
        var payload = new PaymentCaptured("ORD-020", null, null, null, null, null, capturedAt.toString());

        publish(PAYMENT_CAPTURED_TOPIC, payload);

        Awaitility.await().atMost(TIMEOUT).untilAsserted(() -> {
            var fulfillment = fulfillmentRepository.findByOrderId("ORD-020").orElseThrow();
            assertEquals(capturedAt, fulfillment.getPaymentCapturedAt());
            assertEquals(FulfillmentStatus.SCHEDULED, fulfillment.getStatus());
        });
    }

    private static OrderConfirmed orderConfirmed(String orderId) {
        var address = new OrderConfirmedShippingAddress(
                "Arcadia Customer 2", "2 Book Lane", null, "Madrid", null, "28002", "ES");
        return new OrderConfirmed(
                orderId,
                0,
                "CUST-002",
                "2026-10-14T10:00:00Z",
                List.of(new OrderConfirmedItem("SKU-002", 2), new OrderConfirmedItem("SKU-003", 1)),
                address);
    }

    private void publish(String topic, Object payload) {
        kafka.publish(topic, payload);
    }

    private List<FulfillmentScheduled> awaitScheduled(String orderId) {
        return kafka.awaitByOrderId(orderId, FulfillmentScheduled::getOrderId);
    }

    private List<FulfillmentScheduled> scheduledFor(String orderId) {
        return kafka.byOrderId(orderId, FulfillmentScheduled::getOrderId);
    }
}
