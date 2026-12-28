package dev.ledgerline.reconciliation.application;

import static java.util.Comparator.comparing;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.BreakEvent.Kind;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.ReconciliationException.InvalidResolution;
import dev.ledgerline.reconciliation.domain.ReconciliationException.ResolutionRefused;
import dev.ledgerline.reconciliation.domain.ReconciliationException.UnknownBreak;
import dev.ledgerline.reconciliation.domain.Resolution;
import dev.ledgerline.reconciliation.domain.Resolution.Offset;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.SettlementBreak.Decision;
import dev.ledgerline.reconciliation.domain.SettlementBreak.State;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** What people do about breaks. Whatever they do ends up in the audit trail, with their name. */
public final class BreakService {

    private static final Logger LOG = LoggerFactory.getLogger(BreakService.class);
    private static final int BATCH = 50;

    private final Transactions transactions;
    private final BreakStore breaks;
    private final PostingStore postings;
    private final PostingService poster;
    private final Ledger ledger;
    private final AuditTrail audit;
    private final IdGenerator ids;
    private final Clock clock;

    public BreakService(
            Transactions transactions,
            BreakStore breaks,
            PostingStore postings,
            PostingService poster,
            Ledger ledger,
            AuditTrail audit,
            IdGenerator ids,
            Clock clock) {
        this.transactions = transactions;
        this.breaks = breaks;
        this.postings = postings;
        this.poster = poster;
        this.ledger = ledger;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    public SettlementBreak find(TenantId tenant, UUID id) {
        return breaks.find(tenant, id).orElseThrow(() -> new UnknownBreak(id));
    }

    public List<SettlementBreak> list(TenantId tenant, BreakStore.Filter filter) {
        return breaks.list(tenant, filter);
    }

    public List<BreakEvent> history(SettlementBreak about) {
        return breaks.history(about.id());
    }

    public void addNote(TenantId tenant, UUID id, String operator, String note) {
        transactions.inTransaction(() -> {
            SettlementBreak about = lock(tenant, id);
            breaks.addEvent(id, new BreakEvent(clock.instant(), operator, Kind.NOTE, about.reason(), note));
            audit.changed(target(id));
            return null;
        });
    }

    /**
     * Resolves a break. The same call again changes nothing and gives the same result.
     *
     * @param note why
     * @return the break: RESOLVED, or RESOLVING if the ledger couldn't be reached. Then
     *     {@link #finishResolutions} goes on with it
     * @throws ResolutionRefused if the ledger said no; the break is open again
     */
    public SettlementBreak resolve(TenantId tenant, UUID id, Resolution resolution, String operator, String note) {
        SettlementBreak open = find(tenant, id);
        if (!open.isDecided(resolution, operator, note)) {
            checkAccounts(tenant, open.resolution(id, resolution));
        }
        Optional<Posting> posting = transactions.inTransaction(() -> {
            if (resolution instanceof Offset offset) {
                offset(tenant, id, offset, operator, note);
                return Optional.empty();
            }
            return decide(lock(tenant, id), resolution, operator, note);
        });
        posting.ifPresent(wanted -> {
            try {
                finish(wanted);
            } catch (Unavailable e) {
                LOG.warn("The ledger can't be reached to resolve break {}; it is tried again: {}", id, e.getMessage());
            }
        });
        return find(tenant, id);
    }

    /** Saves the decision. Returns what the ledger has to do for it, if anything. */
    private Optional<Posting> decide(SettlementBreak open, Resolution resolution, String operator, String note) {
        if (open.isDecided(resolution, operator, note)) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        audit.changed(target(open.id()));
        Optional<Posting> posting = open.resolution(ids.next(), resolution);
        if (posting.isEmpty()) {
            resolved(open, new Decision(resolution.describe(), operator, note, now), note);
        } else {
            breaks.update(
                    open.decided(State.RESOLVING, new Decision(resolution.describe(), operator, note, null)),
                    new BreakEvent(
                            now,
                            operator,
                            Kind.RESOLUTION_REQUESTED,
                            open.reason(),
                            resolution.describe() + ": " + note));
            postings.add(posting.get(), now);
        }
        return posting;
    }

    /** Two breaks that explain each other are resolved together, by one decision. */
    private void offset(TenantId tenant, UUID id, Offset offset, String operator, String note) {
        // Always in the same order, so two people offsetting the same pair can't block each other.
        List<SettlementBreak> both = Stream.of(id, offset.otherBreak())
                .distinct()
                .sorted(comparing(UUID::toString))
                .map(one -> lock(tenant, one))
                .toList();
        SettlementBreak first = one(both, id);
        SettlementBreak second = one(both, offset.otherBreak());
        if (first.isDecided(offset, operator, note)) {
            return;
        }
        first.requireOffsetBy(second);
        Instant now = clock.instant();
        resolved(first, new Decision(offset.describe(), operator, note, now), note);
        resolved(second, new Decision(new Offset(id).describe(), operator, note, now), note);
        audit.changed(target(first.id()));
        audit.changed(target(second.id()));
    }

    private static String target(UUID id) {
        return "break " + id;
    }

    private static SettlementBreak one(List<SettlementBreak> breaks, UUID id) {
        return breaks.stream()
                .filter(found -> found.id().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private void resolved(SettlementBreak open, Decision decision, String note) {
        breaks.update(
                open.decided(State.RESOLVED, decision),
                new BreakEvent(
                        decision.at(),
                        decision.by(),
                        Kind.RESOLVED,
                        open.reason(),
                        decision.resolution() + ": " + note));
    }

    /** Accounts that people name must exist, and be of a kind that can take the money. */
    private void checkAccounts(TenantId tenant, Optional<Posting> posting) {
        for (Posting.Entry entry : posting.map(Posting::entries).orElse(List.of())) {
            if (entry.account() instanceof AccountRef.ById(UUID account)) {
                try {
                    SettlementBreak.requireUsable(account, ledger.accountType(tenant, account));
                } catch (Ledger.Refused e) {
                    throw new InvalidResolution("account " + account + " can't be used: " + e.getMessage());
                }
            }
        }
    }

    /** Goes on with resolutions that were interrupted, or that the ledger couldn't take at the time. */
    public void finishResolutions(Duration olderThan) {
        for (Posting posting : postings.pendingResolutions(clock.instant().minus(olderThan), BATCH)) {
            try {
                TenantScope.run(posting.tenant().value(), () -> finish(posting));
            } catch (ResolutionRefused e) {
                LOG.warn("Break {} is open again: {}", posting.breakId(), e.getMessage());
            } catch (RuntimeException e) {
                LOG.warn("Break {} can't be resolved yet, trying again later", posting.breakId(), e);
            }
        }
    }

    private void finish(Posting posting) {
        UUID ledgerTransaction;
        try {
            ledgerTransaction = poster.post(posting);
        } catch (Ledger.Refused e) {
            reopen(posting, e.getMessage());
            throw new ResolutionRefused("the ledger refused it: " + e.getMessage());
        }
        transactions.inTransaction(() -> {
            Instant now = clock.instant();
            // Only one of two who did this at the same time may write it down.
            if (postings.posted(posting.id(), ledgerTransaction, now)) {
                SettlementBreak resolving = lock(posting.tenant(), posting.breakId());
                Decision decision = resolving.decision();
                breaks.update(
                        resolving.decided(
                                State.RESOLVED,
                                new Decision(decision.resolution(), decision.by(), decision.note(), now)),
                        new BreakEvent(
                                now,
                                decision.by(),
                                Kind.RESOLVED,
                                resolving.reason(),
                                "ledger transaction " + ledgerTransaction));
            }
            return null;
        });
    }

    private void reopen(Posting posting, String refusal) {
        transactions.inTransaction(() -> {
            Instant now = clock.instant();
            if (postings.refused(posting.id(), refusal, now)) {
                SettlementBreak resolving = lock(posting.tenant(), posting.breakId());
                breaks.update(
                        resolving.decided(State.OPEN, null),
                        new BreakEvent(now, SettlementBreak.JOB, Kind.RESOLUTION_REFUSED, resolving.reason(), refusal));
            }
            return null;
        });
    }

    private SettlementBreak lock(TenantId tenant, UUID id) {
        return breaks.lock(tenant, id).orElseThrow(() -> new UnknownBreak(id));
    }
}
