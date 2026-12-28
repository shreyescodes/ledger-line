package dev.ledgerline.payment.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * An address and the account it leads to. That account never changes, not even after the address was
 * given up: money sent to an old address must not reach somebody else (ADR-0033).
 *
 * @param id what logs, events and URLs use instead of the address
 * @param account the account in the ledger
 * @param releasedAt when it was given up; null while it is in use
 */
public record PaymentAddress(UUID id, TenantId tenant, Vpa vpa, UUID account, Instant createdAt, Instant releasedAt) {

    public PaymentAddress {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(vpa, "vpa");
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public boolean inUse() {
        return releasedAt == null;
    }

    public PaymentAddress released(Instant now) {
        return new PaymentAddress(id, tenant, vpa, account, createdAt, now);
    }

    /** Its owner wants it back. */
    public PaymentAddress takenBack() {
        return new PaymentAddress(id, tenant, vpa, account, createdAt, null);
    }
}
