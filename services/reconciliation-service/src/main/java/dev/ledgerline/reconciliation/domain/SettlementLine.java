package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.Money;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One line of a PSP's settlement file.
 *
 * @param number its position in the file, from 1
 * @param pspRef the PSP's reference: of the payment, or for a chargeback and its fee the
 *     chargeback's id
 * @param paymentId our payment id; null if the PSP doesn't have one
 */
public record SettlementLine(LocalDate day, int number, String pspRef, UUID paymentId, ItemType type, Money amount) {

    /** What it adds to the PSP's payout. */
    public Money effect() {
        return type.effect(amount);
    }

    public MatchKey key() {
        if (!type.isPayment()) {
            return MatchKey.of(type, pspRef);
        }
        return paymentId == null ? MatchKey.unknownPayment(type, pspRef) : MatchKey.payment(type, paymentId);
    }

    /** The key once we know which payment it is. */
    public MatchKey key(UUID knownPaymentId) {
        return type.isPayment() ? MatchKey.payment(type, knownPaymentId) : key();
    }

    public LinePosition position() {
        return new LinePosition(day, number);
    }

    /** For people: "line 3 of 2026-11-02". */
    public String where() {
        return "line " + number + " of " + day;
    }
}
