package dev.ledgerline.messaging.inbox;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.log.LogContext;
import dev.ledgerline.common.tenant.TenantScope;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Makes a consumer safe against repeated events (invariant I8, ADR-0019). The event's id is recorded
 * in the same database transaction as its effect, so either both are there or neither is.
 *
 * <p>It only covers effects in this database. An effect elsewhere, such as an HTTP call, needs its
 * own protection: queue it in a table here, and give the receiver an idempotency key.
 */
public final class Inbox {

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final JdbcClient everyTenant;
    private final Clock clock;

    /**
     * An inbox in the service's own database.
     *
     * @param everyTenant sees all tenants' rows; only used to delete old ones
     */
    public Inbox(JdbcClient jdbc, PlatformTransactionManager transactionManager, JdbcClient everyTenant, Clock clock) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.everyTenant = everyTenant;
        this.clock = clock;
    }

    /**
     * Runs {@code effect}, in the scope of the event's tenant, unless this consumer already handled
     * the event. If two threads get the same event at once, the second waits on the primary key
     * until the first is done.
     *
     * @param consumer who is asking; several consumers can each handle the same event once
     * @return false if the event was a repeat and nothing was done
     */
    public boolean once(String consumer, EventEnvelope<?> event, Runnable effect) {
        // The scope comes first: the transaction's connection learns its tenant when it is borrowed.
        return TenantScope.<Boolean, RuntimeException>call(
                event.tenantId(),
                () -> LogContext.call(LogContext.EVENT, event.id(), () -> handle(consumer, event, effect)));
    }

    /**
     * Forgets up to {@code limit} events handled before {@code cutoff}. After that a repeat would
     * be handled again, so keep them longer than Kafka keeps the messages.
     */
    public int forget(Instant cutoff, int limit) {
        return everyTenant
                .sql("""
                        DELETE FROM inbox i
                        USING (SELECT consumer, event_id FROM inbox WHERE processed_at < :cutoff
                               ORDER BY processed_at LIMIT :limit FOR UPDATE SKIP LOCKED) old
                        WHERE i.consumer = old.consumer AND i.event_id = old.event_id
                        """)
                .param("cutoff", Timestamp.from(cutoff))
                .param("limit", limit)
                .update();
    }

    private boolean handle(String consumer, EventEnvelope<?> event, Runnable effect) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (!record(consumer, event)) {
                return false;
            }
            effect.run();
            return true;
        }));
    }

    private boolean record(String consumer, EventEnvelope<?> event) {
        return jdbc.sql("""
                        INSERT INTO inbox (consumer, event_id, tenant_id, event_type, processed_at)
                        VALUES (:consumer, :event, :tenant, :type, :now)
                        ON CONFLICT (consumer, event_id) DO NOTHING
                        """)
                        .param("consumer", consumer)
                        .param("event", event.id())
                        .param("tenant", event.tenantId())
                        .param("type", event.type())
                        .param("now", Timestamp.from(Instant.now(clock)))
                        .update()
                == 1;
    }
}
