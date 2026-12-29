package dev.ledgerline.messaging.config;

import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.outbox.Outbox;
import dev.ledgerline.messaging.outbox.OutboxRelay;
import dev.ledgerline.tenancy.EveryTenant;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Map;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * For services that publish events: {@code @Import} it, and create the {@code outbox} table in a
 * migration. Give the scheduler more than one thread ({@code spring.task.scheduling.pool.size}), or
 * a slow broker holds up the service's other jobs.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxConfiguration {

    @Bean
    @ConditionalOnMissingBean
    EventCodec eventCodec() {
        return new EventCodec();
    }

    @Bean
    Outbox outbox(JdbcTemplate jdbc, EventCodec codec, Traces traces) {
        return new Outbox(jdbc, codec, traces);
    }

    /** On the jobs role: it moves every tenant's events, and nothing else may read or change them. */
    @Bean
    OutboxRelay outboxRelay(
            EveryTenant everyTenant,
            KafkaTemplate<String, String> kafka,
            Clock clock,
            OutboxProperties properties,
            MeterRegistry meters) {
        return new OutboxRelay(
                everyTenant.jdbc(),
                everyTenant.transactionManager(),
                kafka::send,
                clock,
                properties.batchSize(),
                properties.sendTimeout(),
                meters);
    }

    @Bean
    @ConditionalOnBooleanProperty(name = "messaging.outbox.relay-enabled", matchIfMissing = true)
    OutboxJobs outboxJobs(
            OutboxRelay relay, KafkaAdmin admin, Clock clock, OutboxProperties properties, MeterRegistry meters) {
        return new OutboxJobs(relay, admin, clock, properties, meters);
    }

    /** The outbox's promises rest on these, so they aren't a per-service choice. */
    @Bean
    DefaultKafkaProducerFactoryCustomizer reliableProducer() {
        return factory -> factory.updateConfigs(Map.of(
                // Confirmed means every in-sync replica has it.
                ProducerConfig.ACKS_CONFIG, "all",
                // The producer's own retries neither duplicate nor reorder.
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true,
                // Give up well before OutboxProperties.sendTimeout; the outbox tries again anyway.
                ProducerConfig.MAX_BLOCK_MS_CONFIG, 5_000,
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000,
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 20_000));
    }
}
