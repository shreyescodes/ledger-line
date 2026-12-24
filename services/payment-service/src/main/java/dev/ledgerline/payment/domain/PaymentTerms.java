package dev.ledgerline.payment.domain;

import dev.ledgerline.common.money.BasisPoints;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.PaymentException.InvalidPayment;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What was asked for. It never changes after the payment is created.
 *
 * @param payer ledger account the money comes from; null if it comes from outside
 * @param payee ledger account it goes to; null if it leaves
 * @param fee the merchant's fee, worked out once (invariant I17); zero for other payments
 * @param refundOf the payment that a refund gives back; null otherwise
 * @param reference the client's own opaque reference; may be null
 */
public record PaymentTerms(
        PaymentId id,
        TenantId tenant,
        PaymentType type,
        UUID payer,
        UUID payee,
        Money amount,
        Money fee,
        PaymentId refundOf,
        String reference,
        Instant createdAt) {

    public PaymentTerms {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(createdAt, "createdAt");
        if (!amount.isPositive()) {
            throw new InvalidPayment("the amount must be positive");
        }
        if (!type.allows(payer != null, payee != null)) {
            throw new InvalidPayment("these payer and payee accounts don't fit a " + type);
        }
        if (payer != null && payer.equals(payee)) {
            throw new InvalidPayment("payer and payee are the same account");
        }
        if ((type == PaymentType.REFUND) != (refundOf != null)) {
            throw new InvalidPayment("a refund, and only a refund, names the payment it gives back");
        }
        if (fee.isNegative() || !amount.isAtLeast(fee)) {
            throw new InvalidPayment("the fee must be between zero and the amount");
        }
    }

    /**
     * A new payment.
     *
     * @param feeBasisPoints what the merchant pays on a merchant payment
     */
    public static PaymentTerms of(
            PaymentId id,
            TenantId tenant,
            PaymentType type,
            UUID payer,
            UUID payee,
            Money amount,
            String reference,
            int feeBasisPoints,
            Instant now) {
        if (type == PaymentType.REFUND) {
            throw new InvalidPayment("a refund is made from the payment it gives back");
        }
        if (!amount.isPositive()) {
            throw new InvalidPayment("the amount must be positive");
        }
        Money fee =
                type == PaymentType.PAYMENT ? BasisPoints.fee(amount, feeBasisPoints) : Money.zero(amount.currency());
        return new PaymentTerms(id, tenant, type, payer, payee, amount, fee, null, reference, now);
    }

    /** A refund of this payment, from the merchant back to whoever paid. */
    public PaymentTerms refund(PaymentId refundId, Money refunded, String refundReference, Instant now) {
        return new PaymentTerms(
                refundId,
                tenant,
                PaymentType.REFUND,
                payee,
                payer,
                refunded,
                Money.zero(refunded.currency()),
                id,
                refundReference,
                now);
    }

    /** Whether the payer's money is held in our books first. From outside there is nothing to hold. */
    public boolean holdsFunds() {
        return payer != null;
    }
}
