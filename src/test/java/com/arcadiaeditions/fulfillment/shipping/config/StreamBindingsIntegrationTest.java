package com.arcadiaeditions.fulfillment.shipping.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.stream.config.BindingProperties;
import org.springframework.cloud.stream.config.BindingServiceProperties;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;

/**
 * Stream bindings for the provider channels (ADR 0003 routes the outbox by binding name) and the consumed
 * order-confirmed / order-cancelled / payment-captured channels. C-02 is a consumed OrderConfirmed; C-21 produces
 * FulfillmentCancelled.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@DockerComposeInitializer.EnableDockerCompose
class StreamBindingsIntegrationTest {

    private static final String GROUP = "fulfillment_shipping";

    @Autowired
    BindingServiceProperties bindings;

    @Autowired
    Environment environment;

    @Test
    void consumerFunctionsReplaceTheArchetype() {
        assertEquals(
                "order-confirmed-event-v1;order-cancelled-event-v1;payment-captured-event-v1",
                environment.getProperty("spring.cloud.function.definition"));
    }

    @Test
    void producedBindingsHaveDestinationTopics() {
        assertDestination("on-fulfillment-scheduled-out", "fulfillment-shipping.fulfillment-scheduled.event.avro.v1");
        assertDestination("on-fulfillment-failed-out", "fulfillment-shipping.fulfillment-failed.event.avro.v1");
        assertDestination(
                "on-fulfillment-ready-to-ship-out", "fulfillment-shipping.fulfillment-ready-to-ship.event.avro.v1");
        assertDestination("on-fulfillment-cancelled-out", "fulfillment-shipping.fulfillment-cancelled.event.avro.v1");
    }

    @Test
    void consumedBindingsHaveTopicAndGroup() {
        assertConsumer("order-confirmed-event-v1-in-0", "orders-checkout.order-confirmed.event.avro.v1", GROUP);
        assertConsumer("order-cancelled-event-v1-in-0", "orders-checkout.order-cancelled.event.avro.v1", GROUP);
        assertConsumer("payment-captured-event-v1-in-0", "payments-processing.payment-captured.event.avro.v1", GROUP);
    }

    private void assertDestination(String bindingName, String topic) {
        BindingProperties binding = bindings.getBindings().get(bindingName);
        assertNotNull(binding, bindingName);
        assertEquals(topic, binding.getDestination(), bindingName);
    }

    private void assertConsumer(String bindingName, String topic, String group) {
        BindingProperties binding = bindings.getBindings().get(bindingName);
        assertNotNull(binding, bindingName);
        assertEquals(topic, binding.getDestination(), bindingName);
        assertEquals(group, binding.getGroup(), bindingName);
    }
}
