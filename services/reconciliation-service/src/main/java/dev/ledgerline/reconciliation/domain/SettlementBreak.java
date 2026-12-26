package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.ReconciliationException.InvalidResolution;
import dev.ledgerline.reconciliation.domain.ReconciliationException.NotOpen;
import dev.ledgerline.reconciliation.domain.Resolution.Accept;
import dev.ledgerline.reconciliation.domain.Resolution.Correct;
import dev.ledgerline.reconciliation.domain.Resolution.Move;
import dev.ledgerline.reconciliation.domain.Resolution.Offset;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A difference between a settlement file and the books, and what became of it.
 *
 * @param day the settlement day whose run found it
 * @param parked what it holds in SUSPENSE, per currency; positive if the PSP paid too little
 * @param related the break of the other side, if the two came too far apart to be matched; or null
 * @param decision what was decided; null while it is open
 */
public record SettlementBreak(
        UUID id,
        TenantId tenant,
        LocalDate day,
        Reason reason,
        State state,
        MatchKey key,
        SettlementLine line,
        BookItem book,
        List<Money> parked,
        String explanation,
        UUID related,
        Instant openedAt,
        Decision decision) {

    /** The actor for everything the job does by itself. */
    public static final String JOB = "reconciliation";

    private static final AccountRef SUSPENSE = new AccountRef.Own(SystemAccount.SUSPENSE);
    /** Moving money there would hide it from the next run, or change nothing. */
    private static final Set<String> NO_DESTINATION =
            Set.of(SystemAccount.PSP_CLEARING.name(), SystemAccount.SUSPENSE.name());

    public enum State {
        OPEN,
        /** Decided, and the ledger is being told. */
        RESOLVING,
        RESOLVED
    }

    /**
     * Who decided what, and why.
     *
     * @param at when it was done; null while the ledger doesn't have it yet
     */
    public record Decision(String resolution, String by, String note, Instant at) {

        boolean isAbout(String otherResolution, String otherBy, String otherNote) {
            return resolution.equals(otherResolution) && by.equals(otherBy) && note.equals(otherNote);
        }
    }

    public SettlementBreak {
        parked = List.copyOf(parked);
    }

    /** A new break. */
    public static SettlementBreak open(
            UUID id, TenantId tenant, LocalDate day, MatchKey key, Finding.Broken finding, Instant now) {
        return new SettlementBreak(
                id,
                tenant,
                day,
                finding.reason(),
                State.OPEN,
                key,
                finding.line(),
                finding.book(),
                finding.left(),
                finding.explanation(),
                finding.related(),
                now,
                null);
    }

    /** The same break, once more is known about it. The day it was found on stays. */
    public SettlementBreak reclassified(Finding.Broken finding) {
        if (reason != Reason.TIMING_DIFF || state != State.OPEN) {
            throw new IllegalStateException("break " + id + " is " + state + " as " + reason);
        }
        return new SettlementBreak(
                id,
                tenant,
                day,
                finding.reason(),
                state,
                key,
                finding.line(),
                finding.book(),
                finding.left(),
                finding.explanation(),
                finding.related(),
                openedAt,
                null);
    }

    public SettlementBreak decided(State next, Decision made) {
        return new SettlementBreak(
                id, tenant, day, reason, next, key, line, book, parked, explanation, related, openedAt, made);
    }

    /** The posting that takes what is left in PSP_CLEARING out of it; empty if nothing is. */
    public Optional<Posting> parking(UUID postingId, LocalDate runDay) {
        return parked.isEmpty()
                ? Optional.empty()
                : Optional.of(Posting.parking(postingId, tenant, runDay, id, parked));
    }

    /**
     * Whether this was decided before, in exactly this way.
     *
     * @throws NotOpen if it was decided in another way, or nobody can decide it
     */
    public boolean isDecided(Resolution resolution, String by, String note) {
        if (state != State.OPEN) {
            if (decision.isAbout(resolution.describe(), by, note)) {
                return true;
            }
            throw new NotOpen(
                    "break " + id + " is " + state + " already: " + decision.resolution() + ", by " + decision.by());
        }
        if (reason == Reason.TIMING_DIFF) {
            throw new NotOpen("the other side of break " + id
                    + " may still come; it resolves itself or becomes a MISSING_IN_PSP or MISSING_IN_LEDGER");
        }
        return false;
    }

    /**
     * What a resolution has to do in the ledger.
     *
     * @return empty if it posts nothing
     * @throws InvalidResolution if it doesn't fit this break
     */
    public Optional<Posting> resolution(UUID postingId, Resolution resolution) {
        List<Posting.Entry> entries = switch (resolution) {
            case Move move -> move(move);
            case Correct correct -> correct(correct);
            case Accept _ -> {
                requireNothingParked();
                yield List.of();
            }
            case Offset _ -> List.of();
        };
        return entries.isEmpty()
                ? Optional.empty()
                : Optional.of(Posting.resolution(postingId, tenant, day, id, entries));
    }

    private List<Posting.Entry> move(Move move) {
        if (parked.isEmpty()) {
            throw new InvalidResolution("break " + id + " has nothing parked, so there is nothing to move");
        }
        Set<CurrencyCode> missing = new HashSet<>();
        parked.forEach(amount -> missing.add(amount.currency()));
        List<Posting.Entry> entries = new ArrayList<>();
        for (Move.Destination destination : move.destinations()) {
            if (!missing.remove(destination.currency())) {
                throw new InvalidResolution("break " + id + " needs one destination for each of " + parked);
            }
            Money amount = parked.stream()
                    .filter(one -> one.currency().equals(destination.currency()))
                    .findFirst()
                    .orElseThrow();
            entries.addAll(Posting.move(amount, destination.account(), SUSPENSE));
        }
        if (!missing.isEmpty()) {
            throw new InvalidResolution("break " + id + " needs a destination for each of " + parked);
        }
        return entries;
    }

    private List<Posting.Entry> correct(Correct correct) {
        requireNothingParked();
        if (!correct.amount().isPositive() || correct.debit().equals(correct.credit())) {
            throw new InvalidResolution("a correction moves a positive amount between two accounts");
        }
        return Posting.move(
                correct.amount(), new AccountRef.ById(correct.debit()), new AccountRef.ById(correct.credit()));
    }

    private void requireNothingParked() {
        if (!parked.isEmpty()) {
            throw new InvalidResolution("break " + id + " has " + parked
                    + " in SUSPENSE, which has to go somewhere: use a move or an offset");
        }
    }

    /** Checks that another break holds the same money the other way round. */
    public void requireOffsetBy(SettlementBreak other) {
        if (other.id.equals(id) || parked.isEmpty()) {
            throw new InvalidResolution("break " + id + " can't be offset against " + other.id);
        }
        if (other.state != State.OPEN) {
            throw new NotOpen("break " + other.id + " is " + other.state);
        }
        Set<Money> opposite = new HashSet<>();
        other.parked.forEach(amount -> opposite.add(amount.negate()));
        if (!opposite.equals(new HashSet<>(parked))) {
            throw new InvalidResolution("break " + id + " holds " + parked + " and break " + other.id + " holds "
                    + other.parked + ", which don't cancel out");
        }
    }

    /**
     * Checks an account that a person chose.
     *
     * @param ledgerType the account's type in the ledger
     */
    public static void requireUsable(UUID account, String ledgerType) {
        if (NO_DESTINATION.contains(ledgerType)) {
            throw new InvalidResolution("account " + account + " is " + ledgerType + ", which can't be used here");
        }
    }
}
