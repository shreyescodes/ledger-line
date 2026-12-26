package dev.ledgerline.ledger.application;

import dev.ledgerline.ledger.domain.TransactionId;
import java.util.List;
import java.util.Optional;

/**
 * A page of transactions.
 *
 * @param nextCursor the id to pass as {@code after} for the next page; empty on the last page
 */
public record TransactionPage(List<RecordedTransaction> transactions, Optional<TransactionId> nextCursor) {

    public TransactionPage {
        transactions = List.copyOf(transactions);
    }
}
