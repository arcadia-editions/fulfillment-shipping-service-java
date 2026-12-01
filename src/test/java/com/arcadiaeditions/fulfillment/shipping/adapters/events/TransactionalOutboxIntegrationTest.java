package com.arcadiaeditions.fulfillment.shipping.adapters.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.arcadiaeditions.fulfillment.shipping.config.DockerComposeInitializer;
import com.arcadiaeditions.fulfillment.shipping.core.domain.FulfillmentStatus;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.FulfillmentShippingService;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.FulfillmentItemInput;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.ScheduleFulfillmentInput;
import com.arcadiaeditions.fulfillment.shipping.core.inbound.dtos.ShippingAddressInput;
import com.arcadiaeditions.fulfillment.shipping.core.outbound.jpa.FulfillmentRepository;
import com.arcadiaeditions.fulfillment.shipping.events.avro.FulfillmentScheduled;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional outbox (ADR 0003, ZFL 184-200): scheduleFulfillment in a transaction that rolls back leaves no
 * Fulfillment, no event_publication row and nothing on the topic; after commit FulfillmentScheduled arrives on Kafka
 * and its publication is completed. Not @Transactional at class level: the binder threads must see the commits.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class TransactionalOutboxIntegrationTest {

    static final String FULFILLMENT_SCHEDULED_TOPIC = "fulfillment-shipping.fulfillment-scheduled.event.avro.v1";
    static final Duration TIMEOUT = KafkaTestSupport.TIMEOUT;

    @Autowired
    FulfillmentShippingService service;

    @Autowired
    FulfillmentRepository fulfillmentRepository;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Value("${spring.kafka.bootstrap-servers}")
    String bootstrapServers;

    @Value("${SCHEMA_REGISTRY_URL}")
    String schemaRegistryUrl;

    KafkaTestSupport kafka;

    @BeforeEach
    void setup() {
        kafka = new KafkaTestSupport(bootstrapServers, schemaRegistryUrl, "outbox-it-", FULFILLMENT_SCHEDULED_TOPIC);
    }

    @AfterEach
    void cleanup() {
        kafka.close();
    }

    @Test
    void rollbackLeavesNoFulfillmentNoPublicationAndNothingOnKafka() {
        String orderId = "ORD-IT-" + UUID.randomUUID();

        transactionTemplate.executeWithoutResult(status -> {
            service.scheduleFulfillment(input(orderId));
            status.setRollbackOnly();
        });

        assertTrue(fulfillmentRepository.findByOrderId(orderId).isEmpty());
        assertEquals(0, publicationsFor(orderId));
        // a later committed event proves the topic is being served; then wait a bounded time and look for ours
        String markerOrderId = "ORD-IT-" + UUID.randomUUID();
        transactionTemplate.executeWithoutResult(status -> service.scheduleFulfillment(input(markerOrderId)));
        awaitScheduled(markerOrderId);
        kafka.pollFor(Duration.ofSeconds(3));
        assertTrue(scheduledFor(orderId).isEmpty(), "rolled back: nothing on the topic");
        assertEquals(0, publicationsFor(orderId));
    }

    @Test
    void commitPublishesFulfillmentScheduledAndCompletesThePublication() {
        String orderId = "ORD-IT-" + UUID.randomUUID();

        var fulfillment = transactionTemplate.execute(status -> service.scheduleFulfillment(input(orderId)));

        assertEquals(FulfillmentStatus.SCHEDULED, fulfillment.getStatus());
        assertTrue(fulfillmentRepository.findByOrderId(orderId).isPresent());
        var scheduled = awaitScheduled(orderId);
        assertEquals(1, scheduled.size());
        assertEquals(
                fulfillment.getFulfillmentId(),
                scheduled.getFirst().getFulfillmentId().toString());
        Awaitility.await().atMost(TIMEOUT).untilAsserted(() -> {
            assertEquals(1, publicationsFor(orderId));
            assertEquals(1, completedPublicationsFor(orderId));
        });
    }

    private int publicationsFor(String orderId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from event_publication where serialized_event like ?",
                Integer.class,
                "%" + orderId + "%");
    }

    private int completedPublicationsFor(String orderId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from event_publication where completion_date is not null and serialized_event like ?",
                Integer.class,
                "%" + orderId + "%");
    }

    private static ScheduleFulfillmentInput input(String orderId) {
        return new ScheduleFulfillmentInput()
                .setOrderId(orderId)
                .setCustomerId("CUST-002")
                .setShippingAddress(new ShippingAddressInput()
                        .setName("Arcadia Customer 2")
                        .setLine1("2 Book Lane")
                        .setCity("Madrid")
                        .setPostalCode("28002")
                        .setCountry("ES"))
                .addItems(new FulfillmentItemInput().setSku("SKU-002").setQuantity(2))
                .addItems(new FulfillmentItemInput().setSku("SKU-003").setQuantity(1));
    }

    private List<FulfillmentScheduled> awaitScheduled(String orderId) {
        return kafka.awaitByOrderId(orderId, FulfillmentScheduled::getOrderId);
    }

    private List<FulfillmentScheduled> scheduledFor(String orderId) {
        return kafka.byOrderId(orderId, FulfillmentScheduled::getOrderId);
    }
}
