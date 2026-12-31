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
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

/**
 * Pessimistic: lock every touched balance row ({@code SELECT ... FOR UPDATE}) in account-id order,
 * check the rules against the locked values, then write. Concurrent postings to the same account
 * queue on the row lock; the fixed lock order means they can't deadlock. Retries only cover the
 * rare transient failure, such as a connection-level deadlock report.
 */
@Component
class OrderedLocksPostingStrategy extends JdbcPostingStrategy {

    OrderedLocksPostingStrategy(
            PostingSql sql,
            PlatformTransactionManager transactionManager,
            PostingOptions options,
            LedgerEvents events,
            MeterRegistry meters) {
        super(
                PostingStrategyName.ORDERED_LOCKS,
                TransactionDefinition.ISOLATION_READ_COMMITTED,
                true,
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
        return sql.writeLocked(draft, plan, identity);
    }
}
