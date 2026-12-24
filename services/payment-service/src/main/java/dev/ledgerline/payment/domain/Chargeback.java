package dev.ledgerline.payment.domain;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * A payer's bank took a payment back. It isn't a payment: nobody asks, the PSP tells us, and the
 * merchant pays (DOMAIN.md E5).
 *
 * @param id the PSP's id for it
 * @param fee what the PSP charges for the dispute; may be zero
 * @param nextAttemptAt when to try to post it again; null if nobody needs to
 */
public record Chargeback(
        UUID id,
        TenantId tenant,
        PaymentId payment,
        Money amount,
        Money fee,
        State state,
        Instant receivedAt,
        int attempts,
        Instant nextAttemptAt) {

    public enum State {
        RECEIVED,
        POSTED,
        /** Can't be posted automatically. There is an incident. */
        NEEDS_REVIEW
    }

    public static Chargeback received(UUID id, Payment payment, Money amount, Money fee, Instant now) {
        return new Chargeback(id, payment.tenant(), payment.id(), amount, fee, State.RECEIVED, now, 0, now);
    }

    public Chargeback finished(State result) {
        if (state != State.RECEIVED || result == State.RECEIVED) {
            throw new IllegalStateException("chargeback " + id + " can't go from " + state + " to " + result);
        }
        return new Chargeback(id, tenant, payment, amount, fee, result, receivedAt, attempts, null);
    }

    public Chargeback retryAt(Instant next) {
        return new Chargeback(id, tenant, payment, amount, fee, state, receivedAt, attempts + 1, next);
    }
}
