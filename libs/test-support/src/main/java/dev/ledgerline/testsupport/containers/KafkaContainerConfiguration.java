package dev.ledgerline.testsupport.containers;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;

/**
 * A real Kafka broker for integration tests. Like the local stack it doesn't create topics on
 * demand, so a test notices when a service forgets to declare one.
 */
@TestConfiguration(proxyBeanMethods = false)
public class KafkaContainerConfiguration {

    @Bean
    @ServiceConnection
    public KafkaContainer kafkaContainer() {
        return create();
    }

    /** For tests that manage the container themselves. */
    public static KafkaContainer create() {
        return new KafkaContainer(ContainerImages.KAFKA).withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false");
    }
}
