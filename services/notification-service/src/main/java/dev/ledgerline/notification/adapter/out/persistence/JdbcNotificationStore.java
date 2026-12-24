package dev.ledgerline.notification.adapter.out.persistence;

import dev.ledgerline.notification.application.NotificationStore;
import dev.ledgerline.notification.domain.Notification;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcNotificationStore implements NotificationStore {

    private final JdbcClient jdbc;
    private final Clock clock;

    JdbcNotificationStore(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public void add(Notification notification) {
        jdbc.sql("""
                        INSERT INTO notification (id, tenant_id, account_id, kind, amount, currency,
                                                  transaction_id, reference, occurred_at, created_at)
                        VALUES (:id, :tenant, :account, :kind, :amount, :currency,
                                :transaction, :reference, :occurredAt, :now)
                        """)
                .param("id", notification.id())
                .param("tenant", notification.tenantId())
                .param("account", notification.accountId())
                .param("kind", notification.kind().name())
                .param("amount", notification.amount().amount())
                .param("currency", notification.amount().currency().code())
                .param("transaction", notification.transactionId())
                .param("reference", notification.reference())
                .param("occurredAt", Timestamp.from(notification.occurredAt()))
                .param("now", Timestamp.from(Instant.now(clock)))
                .update();
    }
}
