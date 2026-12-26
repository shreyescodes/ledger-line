package dev.ledgerline.reconciliation.adapter.batch;

import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.Inquiries;
import dev.ledgerline.reconciliation.application.ItemStore;
import dev.ledgerline.reconciliation.application.Ledger;
import dev.ledgerline.reconciliation.application.MatchService;
import dev.ledgerline.reconciliation.application.Payments.Unresolved;
import dev.ledgerline.reconciliation.application.PostingService;
import dev.ledgerline.reconciliation.application.SettlementFiles;
import dev.ledgerline.reconciliation.application.Transactions;
import dev.ledgerline.reconciliation.application.UnresolvedPayments;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.Candidates;
import dev.ledgerline.reconciliation.domain.LedgerTransaction;
import dev.ledgerline.reconciliation.domain.LinePosition;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * What the steps do, for the tenant and the day of the job that is running. {@code @StepScope} makes
 * one of these per step execution, so that it can have the job's parameters.
 */
@Component
@StepScope
class DayWork {

    private final TenantId tenant;
    private final LocalDate day;
    private final SettlementFiles files;
    private final ItemStore items;
    private final Ledger ledger;
    private final Inquiries inquiries;
    private final MatchService matches;
    private final PostingService postings;
    private final UnresolvedPayments unresolved;
    private final DayStore days;
    private final Transactions transactions;
    private final Clock clock;

    DayWork(
            @Value("#{jobParameters['tenant']}") String tenant,
            @Value("#{jobParameters['day']}") LocalDate day,
            SettlementFiles files,
            ItemStore items,
            Ledger ledger,
            Inquiries inquiries,
            MatchService matches,
            PostingService postings,
            UnresolvedPayments unresolved,
            DayStore days,
            Transactions transactions,
            Clock clock) {
        this.tenant = new TenantId(UUID.fromString(tenant));
        this.day = day;
        this.files = files;
        this.items = items;
        this.ledger = ledger;
        this.inquiries = inquiries;
        this.matches = matches;
        this.postings = postings;
        this.unresolved = unresolved;
        this.days = days;
        this.transactions = transactions;
        this.clock = clock;
    }

    record Posted(Posting posting, UUID ledgerTransaction) {}

    Path fetchFile() {
        return files.fetch(tenant, day);
    }

    void addLines(List<? extends SettlementLine> lines) {
        inTransaction(() -> items.addLines(tenant, List.copyOf(lines)));
    }

    List<LedgerTransaction> recordedAfter(UUID last, int limit) {
        return ledger.recorded(tenant, day, last, limit);
    }

    void addBooks(List<? extends LedgerTransaction> recorded) {
        List<BookItem> books = recorded.stream()
                .flatMap(transaction -> BookItem.of(transaction).stream())
                .toList();
        inTransaction(() -> items.addBooks(tenant, day, books));
    }

    List<SettlementLine> linesWithoutBookAfter(LinePosition last, int limit) {
        return items.linesWithoutBook(tenant, last, limit);
    }

    ItemStore.Answer askAbout(SettlementLine line) {
        return inquiries.about(tenant, line);
    }

    void saveAnswers(List<? extends ItemStore.Answer> answers) {
        inTransaction(() -> items.saveAnswers(tenant, day, List.copyOf(answers)));
    }

    List<BookItem> onUsWithoutLineAfter(UUID last, int limit) {
        return items.onUsWithoutLine(tenant, last, limit);
    }

    /** Null if it is a payment. Spring Batch leaves those out. */
    BookItem onlyIfNoPayment(BookItem onUs) {
        return inquiries.isPayment(tenant, onUs) ? null : onUs;
    }

    void ignore(List<? extends BookItem> books) {
        inTransaction(() -> items.ignore(tenant, List.copyOf(books)));
    }

    List<Candidates> candidatesAfter(MatchKey last, int limit) {
        return items.candidates(tenant, last, limit);
    }

    void match(List<? extends Candidates> candidates) {
        matches.match(tenant, day, candidates);
    }

    void preparePayout() {
        postings.preparePayout(tenant, day);
    }

    List<Posting> pendingAfter(UUID last, int limit) {
        return postings.pending(tenant, day, last, limit);
    }

    Posted post(Posting posting) {
        return new Posted(posting, postings.post(posting));
    }

    void savePosted(List<? extends Posted> posted) {
        posted.forEach(done -> postings.savePosted(done.posting(), done.ledgerTransaction()));
    }

    List<Unresolved> unresolvedAfter(UUID last, int limit) {
        return unresolved.page(tenant, last, limit);
    }

    void tell(List<? extends Unresolved> payments) {
        payments.forEach(payment -> unresolved.tell(tenant, day, payment));
    }

    void complete() {
        int left = unresolved.count(tenant);
        inTransaction(() -> days.complete(tenant, day, left, clock.instant()));
    }

    private void inTransaction(Runnable work) {
        transactions.inTransaction(() -> {
            work.run();
            return null;
        });
    }
}
