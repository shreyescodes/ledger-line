package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.LocalDate;

/** Reconciles a day from start to end, or goes on where an earlier attempt stopped. */
public interface DayRun {

    /**
     * Only for the holder of the tenant's lock.
     *
     * @throws Failed if it had to stop; the next attempt goes on from there
     */
    void run(TenantId tenant, LocalDate day);

    final class Failed extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public Failed(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
