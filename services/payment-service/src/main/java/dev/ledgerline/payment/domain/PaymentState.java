package dev.ledgerline.payment.domain;

import java.util.Set;

/**
 * Where a payment is in its saga (DOMAIN.md §7.2, invariant I14). The database has the same list of
 * transitions and refuses any other.
 */
public enum PaymentState {
    INITIATED,
    FUNDS_HELD,
    PENDING_PSP,
    PSP_SUBMITTED,
    PSP_UNKNOWN,
    PSP_CONFIRMED,
    POSTED,
    COMPLETED,
    COMPENSATING,
    COMPENSATED,
    FAILED;

    /** The states that can follow this one. */
    public Set<PaymentState> next() {
        return switch (this) {
            case INITIATED -> Set.of(FUNDS_HELD, PSP_SUBMITTED, PENDING_PSP, FAILED);
            case FUNDS_HELD -> Set.of(PSP_SUBMITTED, PENDING_PSP);
            case PENDING_PSP -> Set.of(PSP_SUBMITTED, COMPENSATING, FAILED);
            // Back to PENDING_PSP only if no attempt can have reached the PSP (ADR-0006).
            case PSP_SUBMITTED -> Set.of(PSP_CONFIRMED, PSP_UNKNOWN, PENDING_PSP, COMPENSATING, FAILED);
            case PSP_UNKNOWN -> Set.of(PSP_CONFIRMED, COMPENSATING, FAILED);
            case PSP_CONFIRMED -> Set.of(POSTED);
            case POSTED -> Set.of(COMPLETED);
            case COMPENSATING -> Set.of(COMPENSATED);
            case COMPLETED, COMPENSATED, FAILED -> Set.of();
        };
    }

    public boolean isFinal() {
        return next().isEmpty();
    }

    /** Whether the PSP said yes, whatever happened since. */
    public boolean succeededAtPsp() {
        return this == PSP_CONFIRMED || this == POSTED || this == COMPLETED;
    }

    /** Whether the PSP may have the payment, and we wait to hear what became of it. */
    public boolean awaitsPsp() {
        return this == PSP_SUBMITTED || this == PSP_UNKNOWN;
    }
}
