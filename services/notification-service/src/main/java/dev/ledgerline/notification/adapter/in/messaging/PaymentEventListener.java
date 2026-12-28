package dev.ledgerline.notification.adapter.in.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.MalformedEventException;
import dev.ledgerline.messaging.inbox.Inbox;
import dev.ledgerline.notification.application.DeliveryService;
import dev.ledgerline.notification.domain.MerchantEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Turns payment events into webhooks for merchants, once each however often they arrive. Webhooks
 * can overtake each other anyway, so it doesn't matter that retried events do.
 */
@Component
class PaymentEventListener {

    /** Consumer group and inbox name. Changing it would announce all payments to merchants again. */
    static final String CONSUMER = "notification-webhooks";

    private static final Set<String> PAYMENT_FINISHED = Set.of("payment.completed", "payment.failed");
    private static final String COLLECT_CHANGED = "payment.collect.changed";

    private final EventCodec codec;
    private final DeliveryService deliveries;
    private final Consumption consumption;

    PaymentEventListener(EventCodec codec, Inbox inbox, DeliveryService deliveries, MeterRegistry meters, Clock clock) {
        this.codec = codec;
        this.deliveries = deliveries;
        this.consumption = new Consumption(CONSUMER, inbox, meters, clock);
    }

    @ThroughRetryTopics
    @KafkaListener(topics = EventTopics.PAYMENT, groupId = CONSUMER)
    void on(ConsumerRecord<String, String> message) {
        EventEnvelope<JsonNode> event = codec.read(message.value());
        boolean payment = PAYMENT_FINISHED.contains(event.type());
        if (!payment && !event.type().equals(COLLECT_CHANGED)) {
            return; // not for us, and new types may appear at any time
        }
        if (event.version() != 1) {
            throw new MalformedEventException(
                    "can't read version " + event.version() + " of " + event.type() + " yet", null);
        }
        MerchantEvent news = payment
                ? codec.data(event, PaymentFinished.class).toNews(event)
                : codec.data(event, CollectChanged.class).toNews(event);
        consumption.once(event, () -> deliveries.announce(news));
    }

    @DltHandler
    void onDeadLetter(
            ConsumerRecord<String, String> message,
            @Header(name = KafkaHeaders.EXCEPTION_MESSAGE, required = false) String reason) {
        consumption.gaveUp(message, reason);
    }

    /**
     * What merchants get to see of a payment. Each field is here on purpose: a field that is added to
     * the event for our own use doesn't leave the company by itself. The fee is the payee's business
     * only, so it isn't sent.
     */
    record PaymentFinished(
            UUID paymentId,
            String paymentType,
            UUID payerAccountId,
            UUID payeeAccountId,
            long amount,
            String currency,
            UUID refundOf,
            String reference,
            String failureCode) {

        PaymentFinished {
            Objects.requireNonNull(paymentId, "paymentId");
            Objects.requireNonNull(paymentType, "paymentType");
            Objects.requireNonNull(currency, "currency");
        }

        MerchantEvent toNews(EventEnvelope<?> event) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("paymentId", paymentId);
            details.put("paymentType", paymentType);
            details.put("amount", amount);
            details.put("currency", currency);
            details.put("refundOf", refundOf);
            details.put("reference", reference);
            details.put("failureCode", failureCode);
            return news(event, payerAccountId, payeeAccountId, details);
        }
    }

    /** What merchants get to see of a collect request. */
    record CollectChanged(
            UUID collectRequestId,
            String status,
            UUID payerAccountId,
            UUID payeeAccountId,
            long amount,
            String currency,
            String reference,
            Instant expiresAt,
            UUID paymentId) {

        CollectChanged {
            Objects.requireNonNull(collectRequestId, "collectRequestId");
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(payerAccountId, "payerAccountId");
            Objects.requireNonNull(payeeAccountId, "payeeAccountId");
            Objects.requireNonNull(currency, "currency");
            Objects.requireNonNull(expiresAt, "expiresAt");
        }

        MerchantEvent toNews(EventEnvelope<?> event) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("collectRequestId", collectRequestId);
            details.put("status", status);
            details.put("amount", amount);
            details.put("currency", currency);
            details.put("reference", reference);
            details.put("expiresAt", expiresAt.toString());
            details.put("paymentId", paymentId);
            return news(event, payerAccountId, payeeAccountId, details);
        }
    }

    private static MerchantEvent news(EventEnvelope<?> event, UUID payer, UUID payee, Map<String, Object> details) {
        if ((long) details.get("amount") < 1) {
            throw new MalformedEventException("event " + event.id() + " has no positive amount", null);
        }
        details.values().removeIf(Objects::isNull);
        return new MerchantEvent(event.id(), event.tenantId(), event.type(), event.occurredAt(), payer, payee, details);
    }
}
