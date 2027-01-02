package dev.ledgerline.notification.adapter.in.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.MalformedEventException;
import dev.ledgerline.messaging.inbox.Inbox;
import dev.ledgerline.notification.application.LedgerEntry;
import dev.ledgerline.notification.application.NotificationService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Turns ledger events into notifications, once each however often they arrive (ADR-0019). An
 * account's events can be handled out of order; a consumer that minds must check {@code accountSeq}.
 */
@Component
class LedgerEventListener {

    /** Consumer group and inbox name. Changing it makes this service handle all events again. */
    static final String CONSUMER = "notification-service";

    private static final String ENTRY_POSTED = "ledger.entry.posted";

    private final EventCodec codec;
    private final NotificationService notifications;
    private final Consumption consumption;

    LedgerEventListener(
            EventCodec codec, Inbox inbox, NotificationService notifications, MeterRegistry meters, Clock clock) {
        this.codec = codec;
        this.notifications = notifications;
        this.consumption = new Consumption(CONSUMER, inbox, meters, clock);
    }

    @ThroughRetryTopics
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
        consumption.once(event, () -> notifications.entryPosted(entry));
    }

    @DltHandler
    void onDeadLetter(
            ConsumerRecord<String, String> message,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String reason) {
        consumption.gaveUp(message, reason);
    }

    /** The fields this service needs. It ignores the others, so the ledger is free to add more. */
    record EntryPosted(
            UUID transactionId,
            String transactionType,
            String reference,
            UUID accountId,
            String accountType,
            UUID partOf,
            Side side,
            long amount,
            String currency) {

        enum Side {
            DEBIT,
            CREDIT
        }

        EntryPosted {
            Objects.requireNonNull(transactionId, "transactionId");
            Objects.requireNonNull(transactionType, "transactionType");
            Objects.requireNonNull(accountId, "accountId");
            Objects.requireNonNull(accountType, "accountType");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(currency, "currency");
        }

        LedgerEntry toEntry(EventEnvelope<?> event) {
            return new LedgerEntry(
                    event.tenantId(),
                    // Its holder knows the whole account, and not the part that took this entry.
                    partOf == null ? accountId : partOf,
                    accountType,
                    side == Side.CREDIT,
                    money(event),
                    transactionId,
                    transactionType,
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
