package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.ledger.application.LedgerEvents;
import dev.ledgerline.ledger.application.PostingOptions;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.PostingPlan;
import dev.ledgerline.ledger.domain.TransactionDraft;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

/**
 * Optimistic: read balances without locking, check the rules, then update each balance only if
 * it is still what we read ({@code UPDATE ... WHERE version = ? AND held = ?}). If any row changed
 * underneath us, the whole database transaction rolls back and the posting is retried.
 */
@Component
class OptimisticPostingStrategy extends JdbcPostingStrategy {

    OptimisticPostingStrategy(
            PostingSql sql,
            PlatformTransactionManager transactionManager,
            PostingOptions options,
            LedgerEvents events,
            MeterRegistry meters) {
        super(
                PostingStrategyName.OPTIMISTIC,
                TransactionDefinition.ISOLATION_READ_COMMITTED,
                false,
                sql,
                transactionManager,
                options,
                events,
                meters);
    }

    @Override
    PostedTransaction write(
            TransactionDraft draft,
            PostingPlan plan,
            Map<AccountId, AccountBalance> read,
            PostingSql.Identity identity) {
        // A lost race shows up here (and is retried), before any entry claims a sequence number
        // that someone else already holds.
        for (AccountBalance balance : plan.newBalances().values()) {
            if (!sql.updateBalanceIfUnchanged(balance, read.get(balance.accountId()), identity)) {
                throw new OptimisticLockingFailureException(
                        "balance of " + balance.accountId() + " changed after it was read");
            }
        }
        return sql.insert(draft, plan, identity);
    }
}
