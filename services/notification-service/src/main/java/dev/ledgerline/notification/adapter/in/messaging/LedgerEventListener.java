package dev.ledgerline.notification.adapter.in.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.MalformedEventException;
import dev.ledgerline.messaging.inbox.Inbox;
import dev.ledgerline.notification.application.LedgerEntry;
import dev.ledgerline.notification.application.NotificationService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Objects;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.BackOff;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.DltStrategy;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Turns ledger events into notifications, once each however often they arrive (ADR-0019).
 *
 * <p>A message that fails moves to a retry topic and the next one goes ahead, so an account's
 * events can be handled out of order. Notifications don't mind. A consumer that does must not use
 * retry topics, or must check {@code accountSeq}.
 */
@Component
class LedgerEventListener {

    /** Consumer group and inbox name. Changing it makes this service handle all events again. */
    static final String CONSUMER = "notification-service";

    static final String DEAD_LETTERS = EventTopics.LEDGER + "-notification-dlt";

    private static final Logger LOG = LoggerFactory.getLogger(LedgerEventListener.class);
    private static final String ENTRY_POSTED = "ledger.entry.posted";

    private final EventCodec codec;
    private final Inbox inbox;
    private final NotificationService notifications;
    private final Counter handled;
    private final Counter repeated;
    private final Counter dead;

    LedgerEventListener(EventCodec codec, Inbox inbox, NotificationService notifications, MeterRegistry meters) {
        this.codec = codec;
        this.inbox = inbox;
        this.notifications = notifications;
        this.handled = Counter.builder("events.handled")
                .description("Events that had their effect")
                .tag("consumer", CONSUMER)
                .register(meters);
        this.repeated = Counter.builder("events.repeated")
                .description("Repeated deliveries the inbox recognised")
                .tag("consumer", CONSUMER)
                .register(meters);
        this.dead = Counter.builder("events.dead")
                .description("Messages given up on; they are in the dead-letter topic")
                .tag("consumer", CONSUMER)
                .register(meters);
    }

    @RetryableTopic(
            attempts = "${notification.retry.attempts}",
            backOff =
                    @BackOff(
                            delayString = "${notification.retry.delay}",
                            multiplierString = "${notification.retry.multiplier}",
                            maxDelayString = "${notification.retry.max-delay}"),
            topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
            retryTopicSuffix = "-notification-retry",
            dltTopicSuffix = "-notification-dlt",
            dltStrategy = DltStrategy.FAIL_ON_ERROR,
            numPartitions = "${notification.retry.topic-partitions}",
            replicationFactor = "${notification.retry.topic-replicas}")
    @KafkaListener(topics = EventTopics.LEDGER, groupId = CONSUMER)
    void on(ConsumerRecord<String, String> message) {
        EventEnvelope<JsonNode> event = codec.read(message.value());
        if (!event.type().equals(ENTRY_POSTED)) {
            return; // not for us, and new types may appear at any time
        }
        if (event.version() != 1) {
            throw new MalformedEventException(
                    "can't read version " + event.version() + " of " + event.type() + " yet", null);
        }
        LedgerEntry entry = codec.data(event, EntryPosted.class).toEntry(event);
        boolean first = inbox.once(CONSUMER, event, () -> notifications.entryPosted(entry));
        (first ? handled : repeated).increment();
    }

    /**
     * A message nobody could handle stays in the dead-letter topic until someone looks at it. Once
     * the cause is fixed it can be sent to the main topic again: the inbox makes that safe.
     */
    @DltHandler
    void onDeadLetter(
            ConsumerRecord<String, String> message,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String reason) {
        dead.increment();
        // Not the message itself: it might be anything, and logs are read by more people.
        LOG.error(
                "Gave up on a ledger event, see {} partition {} offset {}: {}",
                message.topic(),
                message.partition(),
                message.offset(),
                reason);
    }

    /** The fields this service needs. It ignores the others, so the ledger is free to add more. */
    record EntryPosted(
            UUID transactionId,
            String reference,
            UUID accountId,
            String accountType,
            Side side,
            long amount,
            String currency) {

        enum Side {
            DEBIT,
            CREDIT
        }

        EntryPosted {
            Objects.requireNonNull(transactionId, "transactionId");
            Objects.requireNonNull(accountId, "accountId");
            Objects.requireNonNull(accountType, "accountType");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(currency, "currency");
        }

        LedgerEntry toEntry(EventEnvelope<?> event) {
            return new LedgerEntry(
                    event.tenantId(),
                    accountId,
                    accountType,
                    side == Side.CREDIT,
                    money(event),
                    transactionId,
                    reference,
                    event.occurredAt());
        }

        private Money money(EventEnvelope<?> event) {
            if (amount < 1) {
                throw new MalformedEventException("event " + event.id() + " has the amount " + amount, null);
            }
            try {
                return Money.of(amount, currency);
            } catch (IllegalArgumentException e) {
                throw new MalformedEventException("event " + event.id() + " has an unusable currency", e);
            }
        }
    }
}
