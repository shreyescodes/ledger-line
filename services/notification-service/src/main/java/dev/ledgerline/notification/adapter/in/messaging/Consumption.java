package dev.ledgerline.notification.adapter.in.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.messaging.inbox.Inbox;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** What the listeners have in common: an event has its effect once, and what became of it is counted. */
final class Consumption {

    private static final Logger LOG = LoggerFactory.getLogger(Consumption.class);

    /** From the usual fraction of a second to an event that waited for a service to come back. */
    private static final Duration[] BUCKETS = Stream.of(
                    "PT0.25S", "PT0.5S", "PT1S", "PT2.5S", "PT5S", "PT10S", "PT30S", "PT1M", "PT5M", "PT15M", "PT1H")
            .map(Duration::parse)
            .toArray(Duration[]::new);

    private final String consumer;
    private final Inbox inbox;
    private final Counter handled;
    private final Counter repeated;
    private final Counter dead;
    private final Timer delay;
    private final Clock clock;

    /**
     * Creates the counters.
     *
     * @param consumer who is listening; several consumers can each handle the same event once
     */
    Consumption(String consumer, Inbox inbox, MeterRegistry meters, Clock clock) {
        this.consumer = consumer;
        this.inbox = inbox;
        this.clock = clock;
        this.handled = Counter.builder("events.handled")
                .description("Events that had their effect")
                .tag("consumer", consumer)
                .register(meters);
        this.repeated = Counter.builder("events.repeated")
                .description("Repeated deliveries the inbox recognised")
                .tag("consumer", consumer)
                .register(meters);
        this.dead = Counter.builder("events.dead")
                .description("Messages given up on; they are in the dead-letter topic")
                .tag("consumer", consumer)
                .register(meters);
        this.delay = Timer.builder("events.delay")
                .description("Time from when something happened until its event had its effect")
                .tag("consumer", consumer)
                .serviceLevelObjectives(BUCKETS)
                .register(meters);
    }

    void once(EventEnvelope<?> event, Runnable effect) {
        if (inbox.once(consumer, event, effect)) {
            handled.increment();
            // From the fact itself: waiting in the outbox and in Kafka counts as much as our own work.
            delay.record(Duration.between(event.occurredAt(), clock.instant()));
        } else {
            repeated.increment();
        }
    }

    /**
     * A message nobody could handle stays in the dead-letter topic until someone looks at it. Once
     * the cause is fixed it can be sent to the main topic again: the inbox makes that safe.
     */
    void gaveUp(ConsumerRecord<String, String> message, String reason) {
        dead.increment();
        // Not the message itself: it might be anything, and logs are read by more people.
        LOG.error(
                "Gave up on an event, see {} partition {} offset {}: {}",
                message.topic(),
                message.partition(),
                message.offset(),
                reason);
    }
}
