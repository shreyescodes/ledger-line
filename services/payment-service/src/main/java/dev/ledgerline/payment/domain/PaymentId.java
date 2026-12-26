package dev.ledgerline.payment.domain;

import java.util.Objects;
import java.util.UUID;

/** Identifies a payment, here, at the PSP and as the reference in the ledger. */
public record PaymentId(UUID value) {

    public PaymentId {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
