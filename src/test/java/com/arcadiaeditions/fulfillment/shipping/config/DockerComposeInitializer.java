package com.arcadiaeditions.fulfillment.shipping.config;

import java.io.File;
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.ComposeContainer;
import org.testcontainers.containers.wait.strategy.Wait;

public class DockerComposeInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {

    private Logger log = LoggerFactory.getLogger(getClass());

    /**
     * Use this annotation to activate TestContainers in your test.
     */
    @Target({ElementType.TYPE})
    @Retention(RetentionPolicy.RUNTIME)
    @org.springframework.test.context.ContextConfiguration(initializers = DockerComposeInitializer.class)
    public @interface EnableDockerCompose {}

    /** name, container port (withExposedService), test host port (ADR 0004), env var, URL template. */
    private record Service(String name, int containerPort, int hostPort, String envVar, String envValueTemplate) {}

    private static final String DOCKER_COMPOSE_FILE = "./docker-compose.yml";

    // Test host ports: default + 100 × 4 (server.port 8104). Container ports stay at the defaults.
    private static final int POSTGRES_PORT = 5832;
    private static final int KAFKA_PORT = 9492;
    private static final int KAFKA_PORT_2 = 19492;
    private static final int SCHEMA_REGISTRY_PORT = 8481;
    private static final int ZOOKEEPER_PORT = 2581;

    private static final List<Service> SERVICES = List.of(
            new Service("postgresql", 5432, POSTGRES_PORT, "DATASOURCE_URL", "jdbc:postgresql://%s:%s/app"),
            new Service("kafka", 9092, KAFKA_PORT, "KAFKA_BOOTSTRAP_SERVERS", "%s:%s"),
            new Service("schema-registry", 8081, SCHEMA_REGISTRY_PORT, "SCHEMA_REGISTRY_URL", "http://%s:%s"));

    /** Ports that actually accept connections. 19492 is published, but Kafka does not listen on it. */
    private static final List<Integer> TEST_HOST_PORTS =
            List.of(POSTGRES_PORT, KAFKA_PORT, SCHEMA_REGISTRY_PORT, ZOOKEEPER_PORT);

    static String HOST = DockerClientFactory.instance().dockerHostIpAddress();
    static ComposeContainer container = new ComposeContainer(new File(DOCKER_COMPOSE_FILE))
            .withEnv("HOST", HOST)
            .withEnv("POSTGRES_PORT", Integer.toString(POSTGRES_PORT))
            .withEnv("KAFKA_PORT", Integer.toString(KAFKA_PORT))
            .withEnv("KAFKA_PORT_2", Integer.toString(KAFKA_PORT_2))
            .withEnv("SCHEMA_REGISTRY_PORT", Integer.toString(SCHEMA_REGISTRY_PORT))
            .withEnv("ZOOKEEPER_PORT", Integer.toString(ZOOKEEPER_PORT));

    static {
        for (Service service : SERVICES) {
            if ("schema-registry".equals(service.name)) {
                container.withExposedService(
                        service.name,
                        service.containerPort,
                        Wait.forHttp("/subjects").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));
            } else {
                container.withExposedService(
                        service.name,
                        service.containerPort,
                        Wait.forListeningPort().withStartupTimeout(Duration.ofMinutes(3)));
            }
        }
    }

    static boolean isContainerRunning = false;

    @Override
    public void initialize(ConfigurableApplicationContext ctx) {
        if (isContainerRunning) {
            log.info("Docker Compose Containers are already running from TestContainers. Skipping...");
        } else if (isTestStackAlreadyRunning()) {
            log.info("Test Docker stack already listening on {}. Skipping Testcontainers...", TEST_HOST_PORTS);
        } else {
            log.info(
                    "Starting Docker Compose Containers from TestContainers on test host ports {}...", TEST_HOST_PORTS);
            container.start();
            isContainerRunning = true;

            for (Service service : SERVICES) {
                int port = container.getServicePort(service.name, service.containerPort);
                log.info("DockerCompose exposed port for {}: {}", service.name, HOST + ":" + port);
                log.info("DockerCompose Service {} listening: {}", service.name, isPortOpen(HOST, port));
            }
        }
        for (Service service : SERVICES) {
            TestPropertyValues.of(
                            service.envVar + "=" + String.format(service.envValueTemplate, HOST, service.hostPort))
                    .applyTo(ctx.getEnvironment());
        }
    }

    /** Another project's default ports must not count. Only this service's test host ports do. */
    private boolean isTestStackAlreadyRunning() {
        return TEST_HOST_PORTS.stream().allMatch(port -> isPortOpen(HOST, port));
    }

    boolean isPortOpen(String host, int port) {
        try (Socket socket = new Socket(host, port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
