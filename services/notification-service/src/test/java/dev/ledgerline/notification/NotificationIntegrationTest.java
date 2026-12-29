package dev.ledgerline.notification;

import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.testsupport.containers.KafkaContainerConfiguration;
import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import dev.ledgerline.testsupport.token.TokenIssuerConfiguration;
import dev.ledgerline.testsupport.trace.RecordedSpans;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.TopicBuilder;

/**
 * The whole service against real Postgres and Kafka, with short retry delays. The test plays
 * ledger-service and payment-service: it owns their topics and publishes to them.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@RequiresDocker
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "notification.lag-interval=PT0.2S",
            "notification.retry.attempts=4",
            "notification.retry.delay=200",
            "notification.retry.multiplier=2",
            "spring.datasource.hikari.connection-timeout=1000",
            "notification.webhooks.key=test-only-key-for-webhook-secrets",
            // Receivers in tests run on this machine. PublicInternetOnlyTest checks what is allowed otherwise.
            "notification.webhooks.allow-any-target=true",
            "notification.webhooks.poll-interval=PT0.05S",
            "notification.webhooks.retries=PT0.1S,PT0.1S,PT0.2S"
        })
@Import({
    PostgresWithAppRoleConfiguration.class,
    KafkaContainerConfiguration.class,
    TokenIssuerConfiguration.class,
    NotificationIntegrationTest.Topics.class
})
@interface NotificationIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    class Topics {

        @Bean
        RecordedSpans recordedSpans() {
            return new RecordedSpans();
        }

        @Bean
        NewTopic ledgerEvents() {
            return TopicBuilder.name(EventTopics.LEDGER).partitions(3).build();
        }

        @Bean
        NewTopic paymentEvents() {
            return TopicBuilder.name(EventTopics.PAYMENT).partitions(3).build();
        }
    }
}
