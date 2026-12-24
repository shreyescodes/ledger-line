package dev.ledgerline.ledger.domain;

import java.util.Objects;
import java.util.UUID;

public record HoldId(UUID value) {

    public HoldId {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
