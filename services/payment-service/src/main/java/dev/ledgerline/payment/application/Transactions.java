package dev.ledgerline.payment.application;

import java.util.function.Supplier;

/** Runs work in one database transaction, or joins the one that is already open. */
public interface Transactions {

    <T> T inTransaction(Supplier<T> work);

    /**
     * Runs work once the open transaction is committed, and never if it isn't. For what can't be
     * rolled back, such as counting.
     */
    void afterCommit(Runnable work);
}
