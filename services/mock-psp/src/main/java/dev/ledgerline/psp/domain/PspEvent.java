package dev.ledgerline.psp.domain;

import java.time.Instant;
import java.util.UUID;

/** Something the PSP tells its client about by webhook. A repeated delivery has the same id. */
public sealed interface PspEvent {

    UUID id();

    Instant occurredAt();

    /**
     * A payment got a result.
     *
     * @param status the status this event claims, which a contradictory one gets wrong
     */
    record PaymentChanged(UUID id, Instant occurredAt, PspPayment payment, PaymentStatus status, String reason)
            implements PspEvent {}

    record ChargedBack(UUID id, Instant occurredAt, Chargeback chargeback) implements PspEvent {}
}
