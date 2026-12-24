package dev.ledgerline.ledger.domain;

import dev.ledgerline.common.money.Money;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The rules every posting strategy shares, as pure functions: given the current balances of the
 * accounts a transaction touches, work out the new balances or refuse the posting.
 *
 * <p>The strategies differ only in how they read and write those balances safely under
 * concurrency (row locks, optimistic versions or serializable isolation).
 */
public final class PostingRules {

    private PostingRules() {}

    /**
     * Plans a posting.
     *
     * @param current the current balances of (at least) every account in the draft
     * @throws UnknownAccountException if an account is missing or belongs to another tenant
     * @throws AccountCurrencyMismatchException if an entry's currency differs from its account's
     * @throws InsufficientFundsException if a non-negative account's available balance would go
     *     below zero, so a posting can't spend money that a hold reserves
     */
    public static PostingPlan plan(TransactionDraft draft, Map<AccountId, AccountBalance> current) {
        PostingPlan plan = applyEntries(draft, current);
        refuseOverdrafts(plan);
        return plan;
    }

    /**
     * Plans the posting that captures a hold. The whole hold is released, and the transaction must
     * take between one minor unit and the held amount out of the held account; a partial capture
     * leaves the rest available again (DOMAIN.md §6, rule 2).
     *
     * @throws HoldNotActiveException if the hold was already resolved
     * @throws InvalidHoldException if the draft doesn't debit the held account, or by more than was
     *     held
     */
    public static PostingPlan planCapture(Hold hold, TransactionDraft draft, Map<AccountId, AccountBalance> current) {
        hold.requireActive();
        AccountBalance before = current.get(hold.accountId());
        if (before == null
                || draft.entries().stream().noneMatch(entry -> entry.account().equals(hold.accountId()))) {
            throw new InvalidHoldException("a capture must debit the held account " + hold.accountId());
        }
        Map<AccountId, AccountBalance> released = new HashMap<>(current);
        released.put(hold.accountId(), before.release(hold.amount()));
        PostingPlan plan = applyEntries(draft, released);
        Money taken =
                before.ledger().minus(plan.newBalances().get(hold.accountId()).ledger());
        if (!taken.isPositive() || !hold.amount().isAtLeast(taken)) {
            throw new InvalidHoldException("a capture of hold " + hold.id() + " must take more than zero and at most "
                    + hold.amount() + " from the held account, not " + taken);
        }
        refuseOverdrafts(plan);
        return plan;
    }

    private static PostingPlan applyEntries(TransactionDraft draft, Map<AccountId, AccountBalance> current) {
        SortedMap<AccountId, AccountBalance> balances = new TreeMap<>();
        List<PostingPlan.PlannedEntry> planned = new ArrayList<>();
        for (EntryDraft entry : draft.entries()) {
            AccountBalance balance = balances.containsKey(entry.account())
                    ? balances.get(entry.account())
                    : current.get(entry.account());
            if (balance == null || !balance.tenantId().equals(draft.tenantId())) {
                throw new UnknownAccountException(entry.account());
            }
            if (!balance.currency().equals(entry.amount().currency())) {
                throw new AccountCurrencyMismatchException(
                        entry.account(), balance.currency(), entry.amount().currency());
            }
            AccountBalance updated = balance.apply(entry.side(), entry.amount().amount());
            balances.put(entry.account(), updated);
            planned.add(new PostingPlan.PlannedEntry(entry, updated.version()));
        }
        return new PostingPlan(planned, balances);
    }

    /** Checked after all entries: a transaction may debit and credit the same account. */
    private static void refuseOverdrafts(PostingPlan plan) {
        for (AccountBalance balance : plan.newBalances().values()) {
            if (balance.type().nonNegative() && balance.available().isNegative()) {
                throw InsufficientFundsException.overdraft(balance.accountId(), balance.available());
            }
        }
    }
}
