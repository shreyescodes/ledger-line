package dev.ledgerline.ledger.application;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.SystemAccountExistsException;
import dev.ledgerline.ledger.domain.TenantId;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/** Accounts and their balance projection. Every lookup is scoped to one tenant. */
public interface AccountStore {

    /**
     * Stores a new account together with its zero opening balance.
     *
     * @throws SystemAccountExistsException if the tenant already has this system account
     */
    void create(Account account);

    Optional<Account> find(TenantId tenant, AccountId account);

    /**
     * Stores a further part of an account (ADR-0047), with its zero opening balance.
     *
     * @param whole the account it is a part of
     * @param number from 1; the first account itself is number 0
     * @return false if the account already has this part
     */
    boolean createPart(Account part, AccountId whole, int number);

    /** Among how many parts an account shares its postings, itself included; empty if there is no such account. */
    OptionalInt parts(TenantId tenant, AccountId account);

    /**
     * Shares new postings among the first {@code number} parts, which all exist.
     *
     * @return false if the account is itself a part, or there is no such account
     */
    boolean shareAmong(TenantId tenant, AccountId account, int number);

    /** The balance of an account and those of its parts, in the order of their numbers. */
    List<AccountBalance> balances(TenantId tenant, AccountId account);

    /** The same, with all these rows locked until the transaction ends, in account-id order like everywhere. */
    List<AccountBalance> lockBalances(TenantId tenant, AccountId account);

    /** The tenant's only account of a system type in this currency. If it has parts, the first. */
    Optional<Account> findSystem(TenantId tenant, AccountType type, CurrencyCode currency);

    List<Account> findAll(TenantId tenant, Collection<AccountId> accounts);

    Optional<AccountBalance> balance(TenantId tenant, AccountId account);

    /** Reads a balance and locks its row until the transaction ends. */
    Optional<AccountBalance> lockBalance(TenantId tenant, AccountId account);

    /** Stores what holds reserve on an account. The caller has locked the balance. */
    void saveHeld(AccountBalance balance, Instant at);
}
