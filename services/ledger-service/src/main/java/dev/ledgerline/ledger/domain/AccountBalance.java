package dev.ledgerline.ledger.domain;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import java.util.Objects;

/**
 * The stored balance of an account.
 *
 * @param raw the raw (debit-positive) sum of the account's entries
 * @param held the sum of the account's ACTIVE holds, in the account's normal direction
 * @param version goes up by one per entry, so each entry's sequence number on the account is the
 *     version it produced. Holds don't change it.
 */
public record AccountBalance(
        AccountId accountId,
        TenantId tenantId,
        AccountType type,
        CurrencyCode currency,
        long raw,
        long held,
        long version) {

    public AccountBalance {
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(currency, "currency");
        if (held < 0) {
            throw new IllegalArgumentException("held can't be negative");
        }
        if (version < 0) {
            throw new IllegalArgumentException("version can't be negative");
        }
    }

    public static AccountBalance opening(Account account) {
        return new AccountBalance(account.id(), account.tenantId(), account.type(), account.currency(), 0, 0, 0);
    }

    /** The balance in the account's normal direction: what people read (DOMAIN.md §5). */
    public Money ledger() {
        return Money.of(Math.multiplyExact(raw, (long) type.normalSign()), currency);
    }

    /** Ledger balance minus active holds: what can still be spent or held (DOMAIN.md §6). */
    public Money available() {
        return ledger().minus(Money.of(held, currency));
    }

    /** This balance and that of another part of the same account, as one. */
    public AccountBalance plus(AccountBalance part) {
        if (type != part.type || !tenantId.equals(part.tenantId) || !currency.equals(part.currency)) {
            throw new IllegalArgumentException(part.accountId + " isn't a part of " + accountId);
        }
        return with(Math.addExact(raw, part.raw), Math.addExact(held, part.held), Math.addExact(version, part.version));
    }

    /** Applies one entry and returns the new balance; its version is the entry's sequence number. */
    public AccountBalance apply(Side side, long amount) {
        return with(Math.addExact(raw, side.signed(amount)), held, Math.addExact(version, 1));
    }

    /**
     * Sets {@code amount} aside for a hold. Every account type needs the money to be there, also the
     * ones that forced debits may take below zero (DOMAIN.md §6, rule 1).
     */
    public AccountBalance reserve(Money amount) {
        if (!currency.equals(amount.currency())) {
            throw new AccountCurrencyMismatchException(accountId, currency, amount.currency());
        }
        if (!available().isAtLeast(amount)) {
            throw InsufficientFundsException.cannotReserve(accountId, amount, available());
        }
        return with(raw, Math.addExact(held, amount.amount()), version);
    }

    /** Gives back what a hold had set aside. */
    public AccountBalance release(Money amount) {
        if (!currency.equals(amount.currency()) || amount.amount() > held) {
            throw new IllegalStateException(
                    "account " + accountId + " holds " + held + " " + currency + ", can't release " + amount);
        }
        return with(raw, held - amount.amount(), version);
    }

    private AccountBalance with(long newRaw, long newHeld, long newVersion) {
        return new AccountBalance(accountId, tenantId, type, currency, newRaw, newHeld, newVersion);
    }
}
