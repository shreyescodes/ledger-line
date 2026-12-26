package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** What matching found out about a line, a ledger transaction, or the two together. */
public sealed interface Finding {

    /** The line; null if the PSP doesn't have it. */
    SettlementLine line();

    /** The ledger transaction; null if the books don't have it. */
    BookItem book();

    /** Both sides say the same. */
    record Matched(SettlementLine line, BookItem book) implements Finding {}

    /**
     * The sides differ.
     *
     * @param explanation what differs, for people
     * @param related the break of the other side, if that was given up before; otherwise null
     */
    record Broken(Reason reason, SettlementLine line, BookItem book, String explanation, UUID related)
            implements Finding {

        /**
         * What this leaves in PSP_CLEARING, per currency, which has to be parked in SUSPENSE. The
         * books put their effect in, and the PSP's payout takes the line's effect out. Positive: the
         * PSP paid too little. Nothing is parked while the other side may still come.
         */
        public List<Money> left() {
            if (reason == Reason.TIMING_DIFF) {
                return List.of();
            }
            List<Money> left = new ArrayList<>();
            if (book != null) {
                left.add(book.effect());
            }
            if (line != null) {
                CurrencyCode currency = line.amount().currency();
                if (!left.isEmpty() && left.getFirst().currency().equals(currency)) {
                    left.set(0, left.getFirst().minus(line.effect()));
                } else {
                    left.add(line.effect().negate());
                }
            }
            return left.stream().filter(amount -> !amount.isZero()).toList();
        }
    }
}
