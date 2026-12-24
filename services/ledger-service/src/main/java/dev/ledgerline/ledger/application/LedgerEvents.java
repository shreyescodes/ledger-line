package dev.ledgerline.ledger.application;

import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.PostedTransaction;
import java.util.Map;

/**
 * Tells the rest of the platform what happened in the books (invariant I8). Every method must be
 * called inside the database transaction that makes the change, after it has locked the balances
 * involved: then the event exists exactly if the change does, and an account's events keep the
 * order of its history.
 */
public interface LedgerEvents {

    void accountOpened(Account account);

    /**
     * A transaction was posted.
     *
     * @param types the type of every account the transaction touches
     */
    void transactionPosted(PostedTransaction transaction, Map<AccountId, AccountType> types);

    /** A hold was authorized, captured, voided or expired. */
    void holdChanged(Hold hold);
}
