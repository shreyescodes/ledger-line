package dev.ledgerline.ledger.application;

import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.TransactionDraft;

/**
 * Posts a transaction atomically: entries, transaction row and balance projection in one database
 * transaction, without ever letting a non-negative account's available balance go below zero under
 * concurrency.
 *
 * <p>Each strategy depends on its own isolation level and retry rules, so it is also the
 * {@link LedgerTransactions} that anything combined with a posting has to run in.
 */
public interface PostingStrategy extends LedgerTransactions {

    PostingStrategyName name();

    /**
     * Posts the draft, or refuses it and writes nothing.
     *
     * @throws dev.ledgerline.ledger.domain.LedgerException when the ledger refuses the posting
     * @throws PostingContentionException when retries ran out under contention
     */
    PostedTransaction post(TransactionDraft draft);

    /**
     * Posts the draft to exactly the accounts it names, even if they have parts. For moving money between
     * the parts of one account (ADR-0048).
     */
    PostedTransaction postToNamedAccounts(TransactionDraft draft);

    /**
     * Posts the draft and releases the hold's reservation from the held account's balance. Marking
     * the hold itself CAPTURED is the caller's job, in the same {@link #inTransaction} and with the
     * hold's row locked.
     */
    PostedTransaction postCapture(Hold hold, TransactionDraft draft);
}
