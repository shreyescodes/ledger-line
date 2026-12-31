package dev.ledgerline.ledger.application;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.InvalidTransactionException;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.Side;
import dev.ledgerline.ledger.domain.SystemAccountExistsException;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionType;
import dev.ledgerline.ledger.domain.UnknownAccountException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** The ledger's use cases. Postings go through whichever {@link PostingStrategy} is configured. */
public final class LedgerService {

    public static final int MAX_STATEMENT_PAGE = 200;

    private final AccountStore accounts;
    private final PostingStrategy posting;
    private final StatementQuery statements;
    private final LedgerEvents events;
    private final IdGenerator ids;
    private final Clock clock;
    private final int feeParts;

    public LedgerService(
            AccountStore accounts,
            PostingStrategy posting,
            StatementQuery statements,
            LedgerEvents events,
            IdGenerator ids,
            Clock clock,
            PostingOptions options) {
        this.accounts = accounts;
        this.posting = posting;
        this.statements = statements;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
        this.feeParts = options.feeParts();
    }

    public PostingStrategyName postingStrategy() {
        return posting.name();
    }

    public Account openAccount(TenantId tenant, AccountType type, CurrencyCode currency, String holderRef) {
        Account account = newAccount(tenant, type, currency, holderRef);
        return posting.inTransaction(() -> {
            accounts.create(account);
            events.accountOpened(account);
            openMissingParts(account, 1);
            return account;
        });
    }

    private Account newAccount(TenantId tenant, AccountType type, CurrencyCode currency, String holderRef) {
        return new Account(new AccountId(ids.next()), tenant, type, currency, holderRef, Instant.now(clock));
    }

    /** @param next the number of the first part that may be missing */
    private void openMissingParts(Account first, int next) {
        if (!first.type().canHaveParts()) {
            return;
        }
        for (int number = next; number < feeParts; number++) {
            Account part = newAccount(first.tenantId(), first.type(), first.currency(), null);
            if (accounts.createPart(part, first.id(), number)) {
                events.accountOpened(part);
            }
        }
    }

    /**
     * The tenant's system account of this type, opened now if it isn't there yet. Any number of
     * callers can ask at the same moment: the database lets one create it, and the others find it.
     * An account for fees that has fewer parts than configured gets the others now.
     */
    public Account systemAccount(TenantId tenant, AccountType type, CurrencyCode currency) {
        if (!type.system()) {
            throw new IllegalArgumentException(type + " accounts belong to a holder, they aren't system accounts");
        }
        Account account = accounts.findSystem(tenant, type, currency).orElseGet(() -> {
            try {
                return openAccount(tenant, type, currency, null);
            } catch (SystemAccountExistsException e) {
                return accounts.findSystem(tenant, type, currency).orElseThrow(() -> e);
            }
        });
        if (type.canHaveParts() && feeParts > 1) {
            int there = accounts.balances(tenant, account.id()).size();
            if (there < feeParts) {
                posting.inTransaction(() -> {
                    openMissingParts(account, there);
                    return null;
                });
            }
        }
        return account;
    }

    public PostedTransaction post(TransactionDraft draft) {
        return posting.post(draft);
    }

    /**
     * Moves value from one account to another of the same category, e.g. wallet to wallet. For
     * credit-normal accounts that is a debit of {@code from}; for debit-normal ones, a credit.
     */
    public PostedTransaction transfer(TenantId tenant, AccountId from, AccountId to, Money amount, String reference) {
        if (from.equals(to)) {
            throw new InvalidTransactionException("can't transfer from an account to itself");
        }
        Map<AccountId, Account> found = accounts.findAll(tenant, List.of(from, to)).stream()
                .collect(Collectors.toMap(Account::id, Function.identity()));
        Account source = found.get(from);
        Account target = found.get(to);
        if (source == null) {
            throw new UnknownAccountException(from);
        }
        if (target == null) {
            throw new UnknownAccountException(to);
        }
        if (source.type().category() != target.type().category()) {
            throw new InvalidTransactionException("a transfer moves value between accounts of the same category; "
                    + source.type() + " and " + target.type() + " differ, so post a transaction instead");
        }
        Side decrease = source.type().category().normalSide().opposite();
        TransactionDraft draft = new TransactionDraft(
                tenant,
                TransactionType.TRANSFER,
                reference,
                List.of(new EntryDraft(from, decrease, amount), new EntryDraft(to, decrease.opposite(), amount)));
        return posting.post(draft);
    }

    public AccountView account(TenantId tenant, AccountId id) {
        Account account = accounts.find(tenant, id).orElseThrow(() -> new UnknownAccountException(id));
        if (!account.type().canHaveParts()) {
            AccountBalance balance = accounts.balance(tenant, id).orElseThrow(() -> new UnknownAccountException(id));
            return new AccountView(account, balance, List.of());
        }
        List<AccountBalance> parts = accounts.balances(tenant, id);
        AccountBalance whole =
                parts.stream().reduce(AccountBalance::plus).orElseThrow(() -> new UnknownAccountException(id));
        List<AccountId> ids = parts.size() == 1
                ? List.of()
                : parts.stream().map(AccountBalance::accountId).toList();
        return new AccountView(account, whole, ids);
    }

    public StatementPage statement(TenantId tenant, AccountId id, long afterSeq, int limit) {
        if (accounts.find(tenant, id).isEmpty()) {
            throw new UnknownAccountException(id);
        }
        int pageSize = Math.clamp(limit, 1, MAX_STATEMENT_PAGE);
        return statements.page(tenant, id, Math.max(0, afterSeq), pageSize);
    }
}
