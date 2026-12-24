package dev.ledgerline.messaging;

import dev.ledgerline.messaging.config.InboxConfiguration;
import dev.ledgerline.messaging.config.OutboxConfiguration;
import dev.ledgerline.testsupport.containers.KafkaContainerConfiguration;
import dev.ledgerline.testsupport.containers.PostgresContainerConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Clock;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * The library's real configuration against real Postgres and Kafka. The scheduled relay is off, so
 * tests decide when events are published.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@RequiresDocker
@SpringBootTest(
        classes = MessagingIntegrationTest.App.class,
        properties = {
            "messaging.outbox.relay-enabled=false",
            "spring.sql.init.mode=always",
            "spring.sql.init.schema-locations=classpath:messaging-tables.sql"
        })
@interface MessagingIntegrationTest {

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({
        OutboxConfiguration.class,
        InboxConfiguration.class,
        PostgresContainerConfiguration.class,
        KafkaContainerConfiguration.class
    })
    class App {

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        @Bean
        MeterRegistry meters() {
            return new SimpleMeterRegistry();
        }
    }
}
