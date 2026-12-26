package dev.ledgerline.reconciliation.application;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What payment-service knows. Every method throws {@link Unavailable} if there is no usable answer. */
public interface Payments {

    /** Empty if the tenant has no such payment. */
    Optional<Standing> find(TenantId tenant, UUID payment);

    List<Standing> withPspRef(TenantId tenant, String pspRef);

    /**
     * Tells payment-service that the PSP settled a payment. If it didn't know the outcome yet, it
     * finishes the payment now (ADR-0027).
     *
     * @return empty if the tenant has no such payment
     */
    Optional<Standing> settled(TenantId tenant, UUID payment, String pspRef, Money amount);

    /** Tells it that no file has an unresolved payment so far. */
    Optional<Standing> notYet(TenantId tenant, UUID payment);

    /** Tells it that no file will ever have an unresolved payment. */
    Optional<Standing> never(TenantId tenant, UUID payment);

    /**
     * Payments whose outcome payment-service couldn't find out, by id.
     *
     * @param after the last one of the previous page; null for the first page
     */
    List<Unresolved> unresolved(TenantId tenant, UUID after, int limit);

    /**
     * Where a payment is.
     *
     * @param transactionId its ledger transaction; null if it has none
     */
    record Standing(UUID id, Status status, UUID transactionId) {}

    enum Status {
        /** On its way: nobody can say yet that it won't be booked. */
        IN_PROGRESS,
        /** The PSP never told us the outcome. */
        UNKNOWN,
        COMPLETED,
        FAILED
    }

    /**
     * A payment without an outcome.
     *
     * @param validUntil until when the PSP may execute it; null if it doesn't have it
     */
    record Unresolved(UUID id, Instant createdAt, Instant validUntil) {}
}
