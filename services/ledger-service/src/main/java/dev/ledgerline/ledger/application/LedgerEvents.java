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

    /** An account got a further part, which shares its postings (ADR-0047). */
    void partOpened(Account part, AccountId whole);

    /**
     * A transaction was posted.
     *
     * @param accounts every account the transaction has an entry on
     */
    void transactionPosted(PostedTransaction transaction, Map<AccountId, EntryAccount> accounts);

    /** A hold was authorized, captured, voided or expired. */
    void holdChanged(Hold hold);

    /**
     * What an event says about the account of an entry.
     *
     * @param partOf the account it is a part of; null for nearly all
     */
    record EntryAccount(AccountType type, AccountId partOf) {}
}
