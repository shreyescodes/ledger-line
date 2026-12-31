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
 * Serializable: plain reads and writes, but at SERIALIZABLE isolation. Postgres detects any
 * interleaving that couldn't have happened one-at-a-time and aborts one side with 40001; that
 * side is retried from the start.
 */
@Component
class SerializablePostingStrategy extends JdbcPostingStrategy {

    SerializablePostingStrategy(
            PostingSql sql,
            PlatformTransactionManager transactionManager,
            PostingOptions options,
            LedgerEvents events,
            MeterRegistry meters) {
        super(
                PostingStrategyName.SERIALIZABLE,
                TransactionDefinition.ISOLATION_SERIALIZABLE,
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
        sql.updateBalances(plan, identity);
        return sql.insert(draft, plan, identity);
    }
}
