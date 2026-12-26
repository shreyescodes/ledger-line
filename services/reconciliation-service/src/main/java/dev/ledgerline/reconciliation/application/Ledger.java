package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.LedgerTransaction;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** The books. Every method throws {@link Unavailable} if there is no usable answer. */
public interface Ledger {

    /**
     * What was recorded on a UTC day, oldest first.
     *
     * @param after the last transaction of the previous page; null for the first page
     */
    List<LedgerTransaction> recorded(TenantId tenant, LocalDate day, UUID after, int limit);

    List<LedgerTransaction> withReference(TenantId tenant, String reference);

    /**
     * The type of an account.
     *
     * @throws Refused if the tenant doesn't have it
     */
    String accountType(TenantId tenant, UUID account);

    /**
     * Posts a transaction, with its reference as the idempotency key.
     *
     * @return the ledger's id for it
     * @throws Refused if the ledger will never take it
     */
    UUID post(Posting posting);

    /** The ledger's answer is no. */
    final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public Refused(String code, String detail) {
            super(code + ": " + detail);
        }
    }
}
