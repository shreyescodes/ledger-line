package dev.ledgerline.ledger.application;

import java.util.function.Supplier;

/** Runs ledger work atomically. The work is what the use cases do; how to make it safe is here. */
public interface LedgerTransactions {

    /**
     * Runs {@code work} in one database transaction: all of its writes commit, or none do. When it
     * loses a race it is run again from the start, so it must not have effects outside the
     * database. A call from inside {@code work} joins the transaction that is already open.
     *
     * @throws PostingContentionException when retries ran out under contention
     */
    <T> T inTransaction(Supplier<T> work);

    /**
     * Runs {@code work} inside the open transaction. If it throws, its own writes are undone and
     * the exception continues, but the surrounding transaction can still go on and commit.
     */
    <T> T undoingOnFailure(Supplier<T> work);
}
