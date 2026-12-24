package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.payment.application.WebhookEvents;
import dev.ledgerline.payment.domain.PaymentId;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcWebhookEvents implements WebhookEvents {

    private final JdbcClient jdbc;

    JdbcWebhookEvents(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * If the same event is being handled right now, this waits for it. The other transaction then
     * either committed (nothing left to do) or rolled back (it is ours).
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean record(UUID eventId, String type, PaymentId payment, Instant now) {
        return jdbc.sql("""
                                INSERT INTO webhook_event (id, type, payment_id, received_at)
                                VALUES (:id, :type, :payment, :now)
                                ON CONFLICT (id) DO NOTHING
                                """)
                        .param("id", eventId)
                        .param("type", type)
                        .param("payment", payment.value())
                        .param("now", timestamp(now))
                        .update()
                == 1;
    }

    @Override
    public int deleteOlderThan(Instant cutoff, int limit) {
        return jdbc.sql("""
                        DELETE FROM webhook_event
                        WHERE id IN (SELECT id FROM webhook_event WHERE received_at < :cutoff
                                     ORDER BY received_at LIMIT :limit)
                        """)
                .param("cutoff", timestamp(cutoff))
                .param("limit", limit)
                .update();
    }
}
