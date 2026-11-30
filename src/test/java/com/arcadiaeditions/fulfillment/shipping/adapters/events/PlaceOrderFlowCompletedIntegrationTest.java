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
import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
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
 * Registry; no record key, as the StreamBridge producers send none (the consumers read Long keys). Not transactional: the binder threads must see the commits. The test starts the two consumer bindings
 * that application-test.yml leaves stopped.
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
    static final Duration TIMEOUT = Duration.ofSeconds(60);

    @Autowired
    FulfillmentRepository fulfillmentRepository;

    @Value("${spring.kafka.bootstrap-servers}")
    String bootstrapServers;

    @Value("${SCHEMA_REGISTRY_URL}")
    String schemaRegistryUrl;

    KafkaConsumer<String, byte[]> consumer;
    KafkaAvroDeserializer avroDeserializer;
    final List<ConsumerRecord<String, byte[]>> received = new ArrayList<>();

    @BeforeEach
    void setup() {
        received.clear();
        var props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "place-order-flow-completed-it-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        consumer = new KafkaConsumer<>(props);
        avroDeserializer = new KafkaAvroDeserializer();
        avroDeserializer.configure(serdeConfig(), false);
        consumer.subscribe(List.of(FULFILLMENT_SCHEDULED_TOPIC));
    }

    @AfterEach
    void cleanup() {
        consumer.close();
        avroDeserializer.close();
    }

    /** C-02 shape with a fresh orderId: data.sql has no ORD-002 row, but the database can outlive a run. */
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
        Awaitility.await()
                .pollDelay(Duration.ofSeconds(5))
                .atMost(Duration.ofSeconds(15))
                .until(() -> {
                    poll();
                    return true;
                });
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
        var props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, KafkaAvroSerializer.class);
        props.putAll(serdeConfig());
        try (var producer = new KafkaProducer<String, Object>(props)) {
            producer.send(new ProducerRecord<>(topic, null, payload)).get();
        } catch (Exception e) {
            throw new IllegalStateException("could not publish to " + topic, e);
        }
    }

    private Map<String, Object> serdeConfig() {
        return Map.of("schema.registry.url", schemaRegistryUrl, "specific.avro.reader", true);
    }

    private void poll() {
        consumer.poll(Duration.ofMillis(500)).forEach(received::add);
    }

    private List<FulfillmentScheduled> awaitScheduled(String orderId) {
        Awaitility.await().atMost(TIMEOUT).until(() -> {
            poll();
            return !scheduledFor(orderId).isEmpty();
        });
        return scheduledFor(orderId);
    }

    private List<FulfillmentScheduled> scheduledFor(String orderId) {
        return received.stream()
                .map(r -> (FulfillmentScheduled) avroDeserializer.deserialize(r.topic(), r.value()))
                .filter(e -> orderId.equals(e.getOrderId().toString()))
                .toList();
    }
}
