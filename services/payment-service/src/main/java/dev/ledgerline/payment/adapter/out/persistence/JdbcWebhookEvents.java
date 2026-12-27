package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.payment.application.WebhookEvents;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.tenancy.EveryTenant;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcWebhookEvents implements WebhookEvents {

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;

    JdbcWebhookEvents(JdbcClient jdbc, EveryTenant everyTenant) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
    }

    /**
     * If the same event is being handled right now, this waits for it. The other transaction then
     * either committed (nothing left to do) or rolled back (it is ours).
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean record(UUID eventId, String type, TenantId tenant, PaymentId payment, Instant now) {
        return record(jdbc, eventId, type, tenant.value(), payment, now);
    }

    /** Whoever {@code database} is, it must be in a transaction. */
    static boolean record(JdbcClient database, UUID eventId, String type, UUID tenant, PaymentId payment, Instant now) {
        return database.sql("""
                                INSERT INTO webhook_event (id, tenant_id, type, payment_id, received_at)
                                VALUES (:id, :tenant, :type, :payment, :now)
                                ON CONFLICT (id) DO NOTHING
                                """)
                        .param("id", eventId)
                        .param("tenant", tenant)
                        .param("type", type)
                        .param("payment", payment.value())
                        .param("now", timestamp(now))
                        .update()
                == 1;
    }

    @Override
    public int deleteOlderThan(Instant cutoff, int limit) {
        return everyTenant
                .jdbc()
                .sql("""
                        DELETE FROM webhook_event
                        WHERE id IN (SELECT id FROM webhook_event WHERE received_at < :cutoff
                                     ORDER BY received_at LIMIT :limit)
                        """)
                .param("cutoff", timestamp(cutoff))
                .param("limit", limit)
                .update();
    }
}
