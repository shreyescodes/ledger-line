package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.ledger.application.LedgerEvents;
import dev.ledgerline.ledger.application.PostingOptions;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.PostingPlan;
import dev.ledgerline.ledger.domain.PostingRules;
import dev.ledgerline.ledger.domain.TransactionDraft;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.HashMap;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What the three strategies share: one database transaction around read, check and write, run again
 * as a whole when it loses a race. A strategy decides the isolation level, whether reading a
 * balance locks it, and how new balances are written.
 */
abstract class JdbcPostingStrategy implements PostingStrategy {

    protected final PostingSql sql;

    private final PostingStrategyName name;
    private final int isolationLevel;
    private final boolean lockBalances;
    private final TransactionTemplate transactions;
    private final TransactionTemplate savepoint;
    private final ConcurrencyRetry retry;
    private final LedgerEvents events;

    JdbcPostingStrategy(
            PostingStrategyName name,
            int isolationLevel,
            boolean lockBalances,
            PostingSql sql,
            PlatformTransactionManager transactionManager,
            PostingOptions options,
            LedgerEvents events,
            MeterRegistry meters) {
        this.name = name;
        this.isolationLevel = isolationLevel;
        this.lockBalances = lockBalances;
        this.sql = sql;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setIsolationLevel(isolationLevel);
        this.savepoint = new TransactionTemplate(transactionManager);
        this.savepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
        this.events = events;
        this.retry = new ConcurrencyRetry(name, options.maxAttempts(), meters);
    }

    /** Writes the plan's new balances, or fails with a retryable error if a race was lost. */
    abstract void writeBalances(PostingPlan plan, Map<AccountId, AccountBalance> read, PostingSql.Identity identity);

    @Override
    public final PostingStrategyName name() {
        return name;
    }

    @Override
    public final PostedTransaction post(TransactionDraft draft) {
        return post(draft, null, PostingRules::plan);
    }

    @Override
    public final PostedTransaction postCapture(Hold hold, TransactionDraft draft) {
        return post(draft, hold.accountId(), (actual, balances) -> PostingRules.planCapture(hold, actual, balances));
    }

    private PostedTransaction post(
            TransactionDraft draft,
            AccountId held,
            BiFunction<TransactionDraft, Map<AccountId, AccountBalance>, PostingPlan> rules) {
        PostingSql.Identity identity = sql.newIdentity(draft);
        return inTransaction(() -> {
            PostingSql.Touched touched = sql.balances(draft, identity, held, lockBalances);
            Map<AccountId, AccountBalance> read = touched.balances();
            PostingPlan plan = rules.apply(touched.draft(), read);
            // Balances first: whoever moves a balance row owns the next sequence numbers on it.
            writeBalances(plan, read, identity);
            PostedTransaction posted = sql.insert(touched.draft(), plan, identity);
            // Here, so that no posting can forget it, and after the balances are locked or written, so
            // that an account's events are in the order of its entries.
            events.transactionPosted(posted, types(read));
            return posted;
        });
    }

    private static Map<AccountId, AccountType> types(Map<AccountId, AccountBalance> balances) {
        Map<AccountId, AccountType> types = new HashMap<>();
        balances.forEach((account, balance) -> types.put(account, balance.type()));
        return types;
    }

    @Override
    public final <T> T inTransaction(Supplier<T> work) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            requireOurIsolationLevel();
            // Joined: a lost race must abort the whole outer transaction, so only that one retries.
            return work.get();
        }
        return retry.run(() -> transactions.execute(status -> work.get()));
    }

    @Override
    public final <T> T undoingOnFailure(Supplier<T> work) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("undoingOnFailure needs an open transaction");
        }
        return savepoint.execute(status -> work.get());
    }

    /**
     * Spring silently ignores the isolation level of a transaction that joins an open one. For the
     * serializable strategy that would switch its overdraft protection off, so fail loudly instead.
     */
    private void requireOurIsolationLevel() {
        Integer active = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (active == null || active != isolationLevel) {
            throw new IllegalStateException(
                    name + " can't post inside a transaction that it didn't open: isolation level is " + active
                            + ", needs " + isolationLevel);
        }
    }
}
