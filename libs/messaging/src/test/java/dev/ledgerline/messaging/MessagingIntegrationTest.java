package dev.ledgerline.messaging;

import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.messaging.config.InboxConfiguration;
import dev.ledgerline.messaging.config.OutboxConfiguration;
import dev.ledgerline.tenancy.config.TenancyConfiguration;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.containers.KafkaContainerConfiguration;
import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Clock;
import java.util.function.Supplier;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * The library's real configuration against real Postgres, with its restricted roles, and Kafka. The scheduled relay is off, so
 * tests decide when events are published.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@RequiresDocker
@SpringBootTest(
        classes = MessagingIntegrationTest.App.class,
        properties = {"messaging.outbox.relay-enabled=false"})
public @interface MessagingIntegrationTest {

    String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({
        TenancyConfiguration.class,
        OutboxConfiguration.class,
        InboxConfiguration.class,
        PostgresWithAppRoleConfiguration.class,
        KafkaContainerConfiguration.class
    })
    class App {

        @Bean
        InitializingBean tables(@DatabaseOwner JdbcTemplate owner) {
            return () -> new ResourceDatabasePopulator(new ClassPathResource("messaging-tables.sql"))
                    .execute(owner.getDataSource());
        }

        @Bean
        Clock clock() {
            return Clock.systemUTC();
        }

        /** Every event is part of the same trace. Services get the real thing from libs/observability. */
        @Bean
        Traces traces() {
            return new Traces() {
                @Override
                public String current() {
                    return TRACE;
                }

                @Override
                public <T> T call(String trace, String step, Supplier<T> work) {
                    return work.get();
                }
            };
        }

        @Bean
        MeterRegistry meters() {
            return new SimpleMeterRegistry();
        }
    }
}
