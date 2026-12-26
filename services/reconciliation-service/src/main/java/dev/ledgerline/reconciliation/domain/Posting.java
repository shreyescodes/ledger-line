package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.Money;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A transaction we want in the ledger. It is saved before the ledger is asked, and its reference
 * finds it there again, so it is never posted twice (ADR-0025).
 *
 * @param day the settlement day whose run wants it, or the day of the break it resolves
 * @param breakId the break it is about; null for a settlement
 */
public record Posting(
        UUID id, TenantId tenant, LocalDate day, Purpose purpose, String reference, UUID breakId, List<Entry> entries) {

    private static final AccountRef CLEARING = new AccountRef.Own(SystemAccount.PSP_CLEARING);
    private static final AccountRef BANK = new AccountRef.Own(SystemAccount.SETTLEMENT_BANK);
    private static final AccountRef SUSPENSE = new AccountRef.Own(SystemAccount.SUSPENSE);

    public enum Purpose {
        /** The PSP's payout. */
        SETTLEMENT("SETTLEMENT"),
        /** Moves what can't be explained out of PSP_CLEARING. */
        PARKING("ADJUSTMENT"),
        /** Moves it on to where it belongs. */
        RESOLUTION("ADJUSTMENT");

        private final String ledgerType;

        Purpose(String ledgerType) {
            this.ledgerType = ledgerType;
        }

        /** The ledger's transaction type. */
        public String ledgerType() {
            return ledgerType;
        }
    }

    public record Entry(AccountRef account, Side side, Money amount) {}

    public Posting {
        entries = List.copyOf(entries);
    }

    /**
     * The PSP pays out a day's net, or collects it.
     *
     * @param net what the lines of the file add up to; not zero
     */
    public static Posting settlement(UUID id, TenantId tenant, LocalDate day, Money net) {
        String reference = "settlement-" + day + "-" + net.currency();
        return new Posting(id, tenant, day, Purpose.SETTLEMENT, reference, null, move(net, BANK, CLEARING));
    }

    /**
     * Moves what a break leaves in PSP_CLEARING to SUSPENSE.
     *
     * @param left per currency; positive if the PSP paid too little
     */
    static Posting parking(UUID id, TenantId tenant, LocalDate day, UUID breakId, List<Money> left) {
        List<Entry> entries = new ArrayList<>();
        left.forEach(amount -> entries.addAll(move(amount, SUSPENSE, CLEARING)));
        return new Posting(id, tenant, day, Purpose.PARKING, "park-" + breakId, breakId, entries);
    }

    static Posting resolution(UUID id, TenantId tenant, LocalDate day, UUID breakId, List<Entry> entries) {
        // Not the break's id: the ledger may refuse, and then the next attempt is another posting.
        return new Posting(id, tenant, day, Purpose.RESOLUTION, "resolve-" + id, breakId, entries);
    }

    /** Debits one account and credits the other; the other way round if the amount is negative. */
    static List<Entry> move(Money amount, AccountRef debit, AccountRef credit) {
        if (amount.isNegative()) {
            return move(amount.negate(), credit, debit);
        }
        return List.of(new Entry(debit, Side.DEBIT, amount), new Entry(credit, Side.CREDIT, amount));
    }
}
