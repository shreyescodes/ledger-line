package dev.ledgerline.reconciliation.application;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Gets saved postings into the ledger, each one once. The ledger is asked for the reference first:
 * its idempotency keys only live for days, and a posting may have waited longer.
 */
public final class PostingService {

    private final Transactions transactions;
    private final PostingStore postings;
    private final ItemStore items;
    private final Ledger ledger;
    private final IdGenerator ids;
    private final Clock clock;

    public PostingService(
            Transactions transactions,
            PostingStore postings,
            ItemStore items,
            Ledger ledger,
            IdGenerator ids,
            Clock clock) {
        this.transactions = transactions;
        this.postings = postings;
        this.items = items;
        this.ledger = ledger;
        this.ids = ids;
        this.clock = clock;
    }

    /** Saves that the PSP's payout has to be posted. Doing it again changes nothing. */
    public void preparePayout(TenantId tenant, LocalDate day) {
        transactions.inTransaction(() -> {
            for (Money net : items.net(tenant, day)) {
                if (!net.isZero()) {
                    postings.add(Posting.settlement(ids.next(), tenant, day, net), clock.instant());
                }
            }
            return null;
        });
    }

    public List<Posting> pending(TenantId tenant, LocalDate day, UUID after, int limit) {
        return postings.pendingForRun(tenant, day, after, limit);
    }

    /**
     * Makes sure the ledger has it.
     *
     * @return the ledger's transaction id
     */
    public UUID post(Posting posting) {
        return ledger.withReference(posting.tenant(), posting.reference()).stream()
                .filter(known -> known.type().equals(posting.purpose().ledgerType()))
                .map(known -> known.id())
                .findFirst()
                .orElseGet(() -> ledger.post(posting));
    }

    public void savePosted(Posting posting, UUID ledgerTransaction) {
        var _ = transactions.inTransaction(() -> postings.posted(posting.id(), ledgerTransaction, clock.instant()));
    }
}
