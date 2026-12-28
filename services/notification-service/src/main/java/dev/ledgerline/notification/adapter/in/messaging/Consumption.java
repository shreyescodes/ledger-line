package dev.ledgerline.notification.adapter.in.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.messaging.inbox.Inbox;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** What the listeners have in common: an event has its effect once, and what became of it is counted. */
final class Consumption {

    private static final Logger LOG = LoggerFactory.getLogger(Consumption.class);

    private final String consumer;
    private final Inbox inbox;
    private final Counter handled;
    private final Counter repeated;
    private final Counter dead;

    /**
     * Creates the counters.
     *
     * @param consumer who is listening; several consumers can each handle the same event once
     */
    Consumption(String consumer, Inbox inbox, MeterRegistry meters) {
        this.consumer = consumer;
        this.inbox = inbox;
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
    }

    void once(EventEnvelope<?> event, Runnable effect) {
        (inbox.once(consumer, event, effect) ? handled : repeated).increment();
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
