package dev.ledgerline.payment.adapter.out.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.outbox.Outbox;
import dev.ledgerline.payment.application.PaymentEvents;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentTerms;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Writes payment events to the outbox, keyed by payment. The data records are the published format:
 * changing them means changing the schemas in libs/messaging (ADR-0018).
 */
@Component
class OutboxPaymentEvents implements PaymentEvents {

    private static final String COMPLETED = "payment.completed";
    private static final String FAILED = "payment.failed";
    private static final int VERSION = 1;

    private final Outbox outbox;
    private final IdGenerator ids;

    OutboxPaymentEvents(Outbox outbox, IdGenerator ids) {
        this.outbox = outbox;
        this.ids = ids;
    }

    @Override
    public void finished(Payment payment) {
        PaymentTerms terms = payment.terms();
        UUID refundOf = terms.refundOf() == null ? null : terms.refundOf().value();
        EventEnvelope<?> event = payment.state() == PaymentState.COMPLETED
                ? event(
                        COMPLETED,
                        payment,
                        new PaymentCompleted(
                                terms.id().value(),
                                terms.type().name(),
                                terms.payer(),
                                terms.payee(),
                                terms.amount().amount(),
                                terms.fee().amount(),
                                terms.amount().currency().code(),
                                refundOf,
                                terms.reference(),
                                payment.transactionId()))
                : event(
                        FAILED,
                        payment,
                        new PaymentFailed(
                                terms.id().value(),
                                terms.type().name(),
                                terms.payer(),
                                terms.payee(),
                                terms.amount().amount(),
                                terms.amount().currency().code(),
                                refundOf,
                                terms.reference(),
                                payment.failureCode()));
        outbox.append(EventTopics.PAYMENT, List.of(event));
    }

    private <T> EventEnvelope<T> event(String type, Payment payment, T data) {
        return new EventEnvelope<>(
                ids.next(),
                type,
                VERSION,
                payment.tenant().value(),
                payment.id().toString(),
                payment.stateSince(),
                data);
    }

    record PaymentCompleted(
            UUID paymentId,
            String paymentType,
            UUID payerAccountId,
            UUID payeeAccountId,
            long amount,
            long fee,
            String currency,
            UUID refundOf,
            String reference,
            UUID transactionId) {}

    record PaymentFailed(
            UUID paymentId,
            String paymentType,
            UUID payerAccountId,
            UUID payeeAccountId,
            long amount,
            String currency,
            UUID refundOf,
            String reference,
            String failureCode) {}
}
