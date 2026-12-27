package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** What we want in the ledger, and whether it is there. */
public interface PostingStore {

    /** Adds it, unless there is one with this reference already. */
    void add(Posting posting, Instant now);

    /**
     * What a day's run still has to post, oldest first.
     *
     * @param after the last one of the previous page; null for the first page
     */
    List<Posting> pendingForRun(TenantId tenant, LocalDate day, UUID after, int limit);

    /** Resolutions the ledger should have had by now, of every tenant. */
    List<Posting> pendingResolutions(Instant createdBefore, int limit);

    /** Whether it was still pending. */
    boolean posted(UUID posting, UUID ledgerTransaction, Instant now);

    /** Whether it was still pending. */
    boolean refused(UUID posting, String refusal, Instant now);
}
