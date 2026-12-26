package dev.ledgerline.ledger.application;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.Side;
import dev.ledgerline.ledger.domain.TransactionId;
import dev.ledgerline.ledger.domain.TransactionType;
import java.time.Instant;
import java.util.List;

/** A transaction read back from the books, with what kind of account each entry is on. */
public record RecordedTransaction(
        TransactionId id, TransactionType type, String reference, Instant recordedAt, List<Entry> entries) {

    public RecordedTransaction {
        entries = List.copyOf(entries);
    }

    public record Entry(AccountId account, AccountType accountType, Side side, Money amount) {}
}
