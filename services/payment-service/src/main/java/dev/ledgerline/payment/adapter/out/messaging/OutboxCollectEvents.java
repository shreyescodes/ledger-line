package dev.ledgerline.payment.adapter.out.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.outbox.Outbox;
import dev.ledgerline.payment.application.CollectEvents;
import dev.ledgerline.payment.domain.CollectRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Writes changes of collect requests to the outbox, keyed by request, so they arrive in order. The
 * customer's address isn't in there: it is personal data (ADR-0033).
 */
@Component
class OutboxCollectEvents implements CollectEvents {

    private static final String CHANGED = "payment.collect.changed";
    private static final int VERSION = 1;

    private final Outbox outbox;
    private final IdGenerator ids;

    OutboxCollectEvents(Outbox outbox, IdGenerator ids) {
        this.outbox = outbox;
        this.ids = ids;
    }

    @Override
    public void changed(CollectRequest request) {
        CollectChanged data = new CollectChanged(
                request.id().value(),
                request.status().label(),
                request.payer(),
                request.payee(),
                request.amount().amount(),
                request.amount().currency().code(),
                request.reference(),
                request.expiresAt(),
                request.payment() == null ? null : request.payment().value());
        outbox.append(
                EventTopics.PAYMENT,
                List.of(new EventEnvelope<>(
                        ids.next(),
                        CHANGED,
                        VERSION,
                        request.tenant().value(),
                        request.id().toString(),
                        request.statusSince(),
                        data)));
    }

    record CollectChanged(
            UUID collectRequestId,
            String status,
            UUID payerAccountId,
            UUID payeeAccountId,
            long amount,
            String currency,
            String reference,
            Instant expiresAt,
            UUID paymentId) {}
}
