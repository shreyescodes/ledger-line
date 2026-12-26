package dev.ledgerline.ledger.application;

import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionId;
import java.time.Instant;
import java.util.List;

/** Finds transactions across all of a tenant's accounts. */
public interface TransactionQuery {

    int MAX_PAGE = 500;

    /**
     * Transactions recorded in a period, in the order of recording.
     *
     * <p>A transaction gets its time shortly before it commits. So a period is only complete a
     * little after its end; whoever needs all of it must not ask at once.
     *
     * @param from the first moment that belongs to the period
     * @param before the first moment that no longer does
     * @param after the last transaction of the previous page; null for the first page
     * @throws IllegalArgumentException if there is no such transaction
     */
    TransactionPage recorded(TenantId tenant, Instant from, Instant before, TransactionId after, int limit);

    /** Transactions that carry this reference, oldest first. At most {@link #MAX_PAGE}. */
    List<RecordedTransaction> withReference(TenantId tenant, String reference);
}
