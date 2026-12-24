package dev.ledgerline.notification.domain;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Something to tell the holder of an account.
 *
 * @param reference opaque reference to the payment behind it; may be null
 * @param occurredAt when the money moved, not when we heard of it
 */
public record Notification(
        UUID id,
        UUID tenantId,
        UUID accountId,
        Kind kind,
        Money amount,
        UUID transactionId,
        String reference,
        Instant occurredAt) {

    /** From the holder's point of view. */
    public enum Kind {
        MONEY_IN,
        MONEY_OUT
    }

    public Notification {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
