package dev.ledgerline.reconciliation.domain;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * What a settlement line and a ledger transaction have in common if they are about the same thing:
 * its type and its id. A payment's id is ours, a chargeback's is the PSP's.
 */
public record MatchKey(String value) {

    public MatchKey {
        Objects.requireNonNull(value, "value");
    }

    /** How the ledger refers to it. */
    static MatchKey of(ItemType type, String reference) {
        return new MatchKey(type + "/" + reference);
    }

    static MatchKey payment(ItemType type, UUID paymentId) {
        return of(type, paymentId.toString());
    }

    /** Every key a line about this payment could have. */
    public static List<MatchKey> ofPayment(UUID paymentId) {
        return Stream.of(ItemType.values())
                .filter(ItemType::isPayment)
                .map(type -> payment(type, paymentId))
                .toList();
    }

    /** For a payment whose id we don't know. A ledger reference never has a colon, so nothing matches it. */
    static MatchKey unknownPayment(ItemType type, String pspRef) {
        return of(type, "psp:" + pspRef);
    }

    /** For a ledger transaction that nothing can match. */
    static MatchKey unmatchable(UUID transactionId) {
        return of(ItemType.OTHER, "tx:" + transactionId);
    }

    @Override
    public String toString() {
        return value;
    }
}
