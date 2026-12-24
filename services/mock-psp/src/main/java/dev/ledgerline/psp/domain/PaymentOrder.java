package dev.ledgerline.psp.domain;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * What a client asks the PSP to do.
 *
 * @param paymentId the client's id. It is also the idempotency key: one id is executed at most once.
 * @param validUntil the PSP must not start executing the payment after this moment. So once it has
 *     passed, "never heard of it" is a final answer.
 */
public record PaymentOrder(UUID paymentId, PaymentKind kind, Money amount, Instant validUntil) {

    /** Whether this is the same payment again. The deadline may differ between attempts. */
    public boolean sameAs(PaymentOrder other) {
        return paymentId.equals(other.paymentId) && kind == other.kind && amount.equals(other.amount);
    }
}
