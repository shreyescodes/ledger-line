package dev.ledgerline.ledger.domain;

import dev.ledgerline.common.money.Money;
import java.io.Serial;

/** The account's available balance doesn't cover the posting or the hold (invariants I5, I13). */
public final class InsufficientFundsException extends LedgerException {

    @Serial
    private static final long serialVersionUID = 1L;

    private InsufficientFundsException(String message) {
        super(message);
    }

    /** A posting would take a non-negative account's available balance below zero. */
    static InsufficientFundsException overdraft(AccountId account, Money resultingAvailable) {
        return new InsufficientFundsException("account " + account + " can't go below zero; the posting would leave "
                + resultingAvailable + " available");
    }

    /** A hold asks for more than the account has available. */
    static InsufficientFundsException cannotReserve(AccountId account, Money requested, Money available) {
        return new InsufficientFundsException(
                "account " + account + " has " + available + " available, not enough to hold " + requested);
    }
}
