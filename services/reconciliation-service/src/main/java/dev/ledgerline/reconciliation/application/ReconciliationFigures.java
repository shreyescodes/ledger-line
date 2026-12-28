package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.Reason;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;

/** Where reconciliation stands, for all tenants together. It doesn't say whose breaks they are. */
public interface ReconciliationFigures {

    /** Breaks that aren't resolved. Reasons without any are left out. */
    Map<Reason, Open> openBreaks();

    /**
     * The first day that isn't reconciled yet for every tenant: all days before it are. Empty if no
     * day was ever started.
     */
    Optional<LocalDate> nextDay();

    /**
     * Breaks with one reason.
     *
     * @param oldest when the oldest of them was found
     */
    record Open(int breaks, Instant oldest) {}
}
