package dev.ledgerline.reconciliation.application;

import static dev.ledgerline.reconciliation.domain.SettlementBreak.JOB;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.Candidates;
import dev.ledgerline.reconciliation.domain.Finding;
import dev.ledgerline.reconciliation.domain.Finding.Broken;
import dev.ledgerline.reconciliation.domain.Finding.Matched;
import dev.ledgerline.reconciliation.domain.LinePosition;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Matching;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.SettlementBreak.Decision;
import dev.ledgerline.reconciliation.domain.SettlementBreak.State;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Compares the two sides and saves what comes out: pairs, breaks, and what has to be parked. */
public final class MatchService {

    private final Matching matching;
    private final Transactions transactions;
    private final ItemStore items;
    private final BreakStore breaks;
    private final PostingStore postings;
    private final IdGenerator ids;
    private final Clock clock;

    public MatchService(
            Matching matching,
            Transactions transactions,
            ItemStore items,
            BreakStore breaks,
            PostingStore postings,
            IdGenerator ids,
            Clock clock) {
        this.matching = matching;
        this.transactions = transactions;
        this.items = items;
        this.breaks = breaks;
        this.postings = postings;
        this.ids = ids;
        this.clock = clock;
    }

    /** All or nothing: a crash can't leave a break without its parking, or a line in between. */
    public void match(TenantId tenant, LocalDate day, Collection<? extends Candidates> candidates) {
        transactions.inTransaction(() -> {
            Waiting waiting = new Waiting(breaks.waiting(
                    tenant, candidates.stream().map(Candidates::key).toList()));
            List<Matched> matched = new ArrayList<>();
            List<Broken> broken = new ArrayList<>();
            Instant now = clock.instant();
            for (Candidates one : candidates) {
                for (Finding finding : matching.decide(one, day)) {
                    SettlementBreak known = waiting.about(finding);
                    switch (finding) {
                        case Matched pair -> {
                            matched.add(pair);
                            if (known != null) {
                                resolve(known, pair, now);
                            }
                        }
                        case Broken difference -> {
                            save(tenant, day, one.key(), difference, known, now);
                            // A TIMING_DIFF takes part in the next run again.
                            if (difference.reason() != Reason.TIMING_DIFF) {
                                broken.add(difference);
                            }
                        }
                    }
                }
            }
            items.matched(tenant, matched);
            items.broken(tenant, broken);
            return null;
        });
    }

    private void resolve(SettlementBreak late, Matched pair, Instant now) {
        String note =
                pair.line().where() + " and ledger transaction " + pair.book().transactionId() + " are the same";
        breaks.update(
                late.decided(State.RESOLVED, new Decision("the other side came", JOB, note, now)),
                new BreakEvent(now, JOB, BreakEvent.Kind.RESOLVED, late.reason(), note));
    }

    private void save(
            TenantId tenant, LocalDate day, MatchKey key, Broken difference, SettlementBreak known, Instant now) {
        if (known != null && difference.reason() == Reason.TIMING_DIFF) {
            return;
        }
        SettlementBreak saved;
        if (known == null) {
            saved = SettlementBreak.open(ids.next(), tenant, day, key, difference, now);
            breaks.open(saved, event(saved, BreakEvent.Kind.OPENED, now));
        } else {
            saved = known.reclassified(difference);
            breaks.update(saved, event(saved, BreakEvent.Kind.RECLASSIFIED, now));
        }
        saved.parking(ids.next(), day).ifPresent(parking -> postings.add(parking, now));
    }

    private static BreakEvent event(SettlementBreak found, BreakEvent.Kind kind, Instant now) {
        return new BreakEvent(now, JOB, kind, found.reason(), found.explanation());
    }

    /** Breaks from earlier runs whose other side may have come now. */
    private static final class Waiting {

        private final Map<LinePosition, SettlementBreak> lines = new HashMap<>();
        private final Map<UUID, SettlementBreak> books = new HashMap<>();

        Waiting(List<SettlementBreak> waiting) {
            for (SettlementBreak late : waiting) {
                if (late.line() == null) {
                    books.put(late.book().transactionId(), late);
                } else {
                    lines.put(late.line().position(), late);
                }
            }
        }

        SettlementBreak about(Finding finding) {
            SettlementLine line = finding.line();
            BookItem book = finding.book();
            SettlementBreak known = line == null ? null : lines.get(line.position());
            return known != null || book == null ? known : books.get(book.transactionId());
        }
    }
}
