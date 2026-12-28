package dev.ledgerline.payment.domain;

import java.util.Objects;
import java.util.UUID;

/** Identifies a collect request. */
public record CollectId(UUID value) {

    public CollectId {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
