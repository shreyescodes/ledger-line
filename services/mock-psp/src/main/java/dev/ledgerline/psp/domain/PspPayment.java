package dev.ledgerline.psp.domain;

import java.time.Instant;

/**
 * A payment as the PSP knows it.
 *
 * @param reason why it was declined; null otherwise
 */
public record PspPayment(
        PaymentOrder order, String pspRef, PaymentStatus status, String reason, Instant createdAt, Instant updatedAt) {

    public PspPayment finish(PaymentStatus result, String why, Instant at) {
        if (status != PaymentStatus.PROCESSING) {
            throw new IllegalStateException("payment " + order.paymentId() + " is already " + status);
        }
        return new PspPayment(order, pspRef, result, why, createdAt, at);
    }
}
