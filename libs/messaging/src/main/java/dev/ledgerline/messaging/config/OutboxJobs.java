package dev.ledgerline.messaging.config;

import dev.ledgerline.messaging.outbox.OutboxPublishException;
import dev.ledgerline.messaging.outbox.OutboxRelay;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the outbox relay and keeps its table small. Publishes {@code outbox_lag_seconds}: the age of
 * the oldest event still waiting, which is what to watch when Kafka is in trouble.
 */
class OutboxJobs {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxJobs.class);
    private static final int CLEANUP_BATCH = 1_000;

    private final OutboxRelay relay;
    private final KafkaAdmin admin;
    private final Clock clock;
    private final OutboxProperties properties;
    private final AtomicLong lagMillis = new AtomicLong();
    private boolean failing;

    OutboxJobs(OutboxRelay relay, KafkaAdmin admin, Clock clock, OutboxProperties properties, MeterRegistry meters) {
        this.relay = relay;
        this.admin = admin;
        this.clock = clock;
        this.properties = properties;
        Gauge.builder("outbox.lag", lagMillis, millis -> millis.get() / 1_000.0)
                .description("Age of the oldest event that isn't published yet")
                .baseUnit("seconds")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${messaging.outbox.poll-interval:PT0.2S}")
    void publish() {
        try {
            relay.publishAll();
            if (failing) {
                LOG.info("Publishing events works again");
                failing = false;
            }
        } catch (OutboxPublishException e) {
            failing = true;
            LOG.warn("Events are waiting in the outbox: {}", e.getMessage());
            createMissingTopics();
        }
    }

    @Scheduled(fixedDelayString = "${messaging.outbox.lag-interval:PT5S}")
    void measureLag() {
        lagMillis.set(relay.lag().toMillis());
    }

    @Scheduled(fixedDelayString = "${messaging.outbox.cleanup-interval:PT10M}", initialDelayString = "PT30S")
    void deleteOldEvents() {
        Instant cutoff = Instant.now(clock).minus(properties.retention());
        int total = 0;
        int deleted;
        do {
            deleted = relay.deletePublished(cutoff, CLEANUP_BATCH);
            total += deleted;
        } while (deleted == CLEANUP_BATCH);
        if (total > 0) {
            LOG.info("Deleted {} published events from the outbox", total);
        }
    }

    /**
     * Topics are normally created at startup. If Kafka was down then, they are still missing now
     * that it is back, and nothing else would create them.
     */
    private void createMissingTopics() {
        try {
            admin.initialize();
        } catch (RuntimeException e) {
            LOG.debug("Couldn't check the topics either", e);
        }
    }
}
