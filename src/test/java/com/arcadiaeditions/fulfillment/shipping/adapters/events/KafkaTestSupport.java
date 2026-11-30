package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import io.confluent.kafka.serializers.KafkaAvroDeserializer;
import io.confluent.kafka.serializers.KafkaAvroSerializer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Function;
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

/**
 * Kafka helpers of the integration tests, Confluent wire format against the compose Schema Registry. The consumer
 * has a fresh group and reads from earliest; publish writes with KafkaAvroSerializer and a null key, as the
 * StreamBridge producers do. Close it after each test.
 */
final class KafkaTestSupport implements AutoCloseable {

    static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final String bootstrapServers;
    private final Map<String, Object> serdeConfig;
    private final KafkaConsumer<String, byte[]> consumer;
    private final KafkaAvroDeserializer avroDeserializer = new KafkaAvroDeserializer();
    private final List<ConsumerRecord<String, byte[]>> received = new ArrayList<>();

    KafkaTestSupport(String bootstrapServers, String schemaRegistryUrl, String groupPrefix, String... topics) {
        this.bootstrapServers = bootstrapServers;
        this.serdeConfig = Map.of("schema.registry.url", schemaRegistryUrl, "specific.avro.reader", true);
        var props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupPrefix + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class);
        consumer = new KafkaConsumer<>(props);
        avroDeserializer.configure(serdeConfig, false);
        consumer.subscribe(List.of(topics));
    }

    void publish(String topic, Object payload) {
        var props = new Properties();
        props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, KafkaAvroSerializer.class);
        props.putAll(serdeConfig);
        try (var producer = new KafkaProducer<String, Object>(props)) {
            producer.send(new ProducerRecord<>(topic, null, payload)).get();
        } catch (Exception e) {
            throw new IllegalStateException("could not publish to " + topic, e);
        }
    }

    void poll() {
        consumer.poll(Duration.ofMillis(500)).forEach(received::add);
    }

    /** Polls until an event of the order is on the topic and returns the events of the order received so far. */
    <T> List<T> awaitByOrderId(String orderId, Function<T, CharSequence> orderIdOf) {
        Awaitility.await().atMost(TIMEOUT).until(() -> {
            poll();
            return !byOrderId(orderId, orderIdOf).isEmpty();
        });
        return byOrderId(orderId, orderIdOf);
    }

    /** The events of the order received so far. */
    @SuppressWarnings("unchecked")
    <T> List<T> byOrderId(String orderId, Function<T, CharSequence> orderIdOf) {
        return received.stream()
                .map(r -> (T) avroDeserializer.deserialize(r.topic(), r.value()))
                .filter(e -> orderId.equals(orderIdOf.apply(e).toString()))
                .toList();
    }

    /** Keeps polling for a bounded time, to look for events that must not come. */
    void pollFor(Duration delay) {
        Awaitility.await().pollDelay(delay).atMost(delay.plusSeconds(10)).until(() -> {
            poll();
            return true;
        });
    }

    @Override
    public void close() {
        consumer.close();
        avroDeserializer.close();
    }
}
