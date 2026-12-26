package dev.ledgerline.reconciliation.application;

import java.util.function.Supplier;

/** Runs work in one database transaction, or joins the one that is already open. */
public interface Transactions {

    <T> T inTransaction(Supplier<T> work);
}
