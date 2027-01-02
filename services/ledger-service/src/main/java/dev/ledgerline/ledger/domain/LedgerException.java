package dev.ledgerline.ledger.domain;

import java.io.Serial;

/**
 * Something the ledger refuses to do. Each subtype maps to one problem type in the API. Sealed, so
 * that mapping is a {@code switch} the compiler checks: a new refusal can't be forgotten there.
 */
public abstract sealed class LedgerException extends RuntimeException
        permits AccountCurrencyMismatchException,
                HoldNotActiveException,
                InsufficientFundsException,
                InvalidHoldException,
                InvalidPartsException,
                InvalidTransactionException,
                SystemAccountExistsException,
                UnknownAccountException,
                UnknownHoldException {

    @Serial
    private static final long serialVersionUID = 1L;

    protected LedgerException(String message) {
        super(message);
    }
}
