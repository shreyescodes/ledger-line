package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A transaction as the ledger recorded it.
 *
 * @param reference what caused it: a payment id, a chargeback's id, or something of our own; may be
 *     null
 */
public record LedgerTransaction(UUID id, String type, String reference, Instant recordedAt, List<Entry> entries) {

    public LedgerTransaction {
        entries = List.copyOf(entries);
    }

    public record Entry(String accountType, Side side, Money amount) {

        /** Debits count as plus. */
        long signed() {
            return side == Side.DEBIT ? amount.amount() : Math.negateExact(amount.amount());
        }
    }
}
