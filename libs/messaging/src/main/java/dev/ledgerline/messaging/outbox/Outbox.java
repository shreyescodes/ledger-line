package dev.ledgerline.messaging.outbox;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.messaging.EventCodec;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Where a service puts the events it wants to publish (invariant I8, ADR-0017): a table, written in
 * the same database transaction as the change the event describes. So there is an event if and only
 * if the change committed. {@link OutboxRelay} sends them to Kafka afterwards.
 *
 * <p>Each service creates the {@code outbox} table in its own migrations.
 */
public final class Outbox {

    private final JdbcTemplate jdbc;
    private final EventCodec codec;
    private final Traces traces;

    public Outbox(JdbcTemplate jdbc, EventCodec codec, Traces traces) {
        this.jdbc = jdbc;
        this.codec = codec;
        this.traces = traces;
    }

    /**
     * Adds events to the current transaction, in the order given.
     *
     * <p>Events with the same key are published in the order their transactions got here. For that
     * to be the order they happened in, first lock whatever orders them, such as the account's
     * balance row, and only then call this.
     *
     * @throws IllegalStateException without an open transaction: the event could then outlive a
     *     change that never committed
     */
    public void append(String topic, List<? extends EventEnvelope<?>> events) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("events must be written in the transaction of the change they describe");
        }
        // The relay sends the event later, from a thread that knows nothing about this.
        String trace = traces.current();
        List<Object[]> rows = new ArrayList<>();
        for (EventEnvelope<?> event : events) {
            rows.add(new Object[] {
                event.id(),
                event.tenantId(),
                topic,
                event.key(),
                event.type(),
                codec.write(event),
                Timestamp.from(event.occurredAt()),
                trace
            });
        }
        jdbc.batchUpdate("""
                INSERT INTO outbox (event_id, tenant_id, topic, event_key, event_type, payload, occurred_at,
                                    traceparent)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, rows);
    }
}
