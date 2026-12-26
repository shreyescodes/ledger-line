package dev.ledgerline.reconciliation.application;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.Candidates;
import dev.ledgerline.reconciliation.domain.Finding.Broken;
import dev.ledgerline.reconciliation.domain.Finding.Matched;
import dev.ledgerline.reconciliation.domain.LinePosition;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Outlook;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Both sides of the comparison: settlement lines, and ledger transactions. */
public interface ItemStore {

    /**
     * What payment-service and the ledger say about a line the books didn't have.
     *
     * @param key the line's key, now that we may know its payment
     * @param note why it is or isn't coming
     * @param books its ledger transaction, if there is one after all
     */
    record Answer(SettlementLine line, MatchKey key, Outlook outlook, String note, List<BookItem> books) {

        public Answer {
            books = List.copyOf(books);
        }
    }

    void addLines(TenantId tenant, List<SettlementLine> lines);

    /** Adds transactions that aren't there yet, except for those reconciliation posted itself. */
    void addBooks(TenantId tenant, LocalDate loadedOn, List<BookItem> books);

    /**
     * Open lines the books don't have, in file order.
     *
     * @param after the last one of the previous page; null for the first page
     */
    List<SettlementLine> linesWithoutBook(TenantId tenant, LinePosition after, int limit);

    void saveAnswers(TenantId tenant, LocalDate day, List<Answer> answers);

    /**
     * Open transactions on us that no line mentions, by transaction id.
     *
     * @param after the last one of the previous page; null for the first page
     */
    List<BookItem> onUsWithoutLine(TenantId tenant, UUID after, int limit);

    /** The PSP has nothing to do with these. */
    void ignore(TenantId tenant, List<BookItem> books);

    /**
     * Everything that is still open, key by key.
     *
     * @param after the last key of the previous page; null for the first page
     * @param limit how many keys
     */
    List<Candidates> candidates(TenantId tenant, MatchKey after, int limit);

    void matched(TenantId tenant, List<Matched> pairs);

    /** Takes these out of the comparison: they have a break now. */
    void broken(TenantId tenant, List<Broken> findings);

    /** Whether any file mentioned this payment. */
    boolean hasLineFor(TenantId tenant, UUID payment);

    /** What the PSP pays out for a day, per currency. Negative if it collects. */
    List<Money> net(TenantId tenant, LocalDate day);
}
