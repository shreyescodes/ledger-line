package dev.ledgerline.ledger.domain;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.util.Objects;

/**
 * A reservation against an account's available balance (DOMAIN.md §6, ADR-0004). It moves no money
 * and creates no entries. Immutable: each transition returns a new value, or refuses.
 *
 * @param reference opaque reference to the payment behind the hold; may be null
 * @param expiresAt when the hold may be released automatically; null means never
 * @param resolvedAt when the hold left ACTIVE; null while it is ACTIVE
 * @param capturedBy the transaction that captured it; null unless CAPTURED
 */
public record Hold(
        HoldId id,
        TenantId tenantId,
        AccountId accountId,
        Money amount,
        String reference,
        Instant createdAt,
        Instant expiresAt,
        HoldStatus status,
        Instant resolvedAt,
        TransactionId capturedBy) {

    public Hold {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(status, "status");
        if (!amount.isPositive()) {
            throw new InvalidHoldException("a hold's amount must be positive, got " + amount);
        }
        if (expiresAt != null && !expiresAt.isAfter(createdAt)) {
            throw new InvalidHoldException("a hold must expire after it is created, not at " + expiresAt);
        }
    }

    /** A new hold. Whether the account can cover it is {@link AccountBalance#reserve}'s decision. */
    public static Hold active(
            HoldId id,
            TenantId tenantId,
            AccountId accountId,
            Money amount,
            String reference,
            Instant createdAt,
            Instant expiresAt) {
        return new Hold(
                id, tenantId, accountId, amount, reference, createdAt, expiresAt, HoldStatus.ACTIVE, null, null);
    }

    public Hold capture(TransactionId transaction, Instant at) {
        return moveTo(HoldStatus.CAPTURED, at, Objects.requireNonNull(transaction, "transaction"));
    }

    /** Releases the hold on purpose. Named after the domain term; {@code void} is a Java keyword. */
    public Hold voided(Instant at) {
        return moveTo(HoldStatus.VOIDED, at, null);
    }

    /** Releases the hold because its time ran out. A hold without an expiry never gets here (I15). */
    public Hold expire(Instant at) {
        if (expiresAt == null || at.isBefore(expiresAt)) {
            throw new InvalidHoldException("hold " + id + " isn't due to expire");
        }
        return moveTo(HoldStatus.EXPIRED, at, null);
    }

    void requireActive() {
        if (status != HoldStatus.ACTIVE) {
            throw new HoldNotActiveException(id, status);
        }
    }

    private Hold moveTo(HoldStatus next, Instant at, TransactionId transaction) {
        if (!status.canMoveTo(next)) {
            throw new HoldNotActiveException(id, status);
        }
        return new Hold(
                id,
                tenantId,
                accountId,
                amount,
                reference,
                createdAt,
                expiresAt,
                next,
                Objects.requireNonNull(at, "at"),
                transaction);
    }
}
