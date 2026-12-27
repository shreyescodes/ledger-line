package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.instant;
import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.ChargebackStore;
import dev.ledgerline.payment.domain.Chargeback;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.tenancy.EveryTenant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcChargebackStore implements ChargebackStore {

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;

    JdbcChargebackStore(JdbcClient jdbc, EveryTenant everyTenant) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
    }

    @Override
    public boolean insert(Chargeback chargeback) {
        return jdbc.sql("""
                                INSERT INTO chargeback
                                    (id, tenant_id, payment_id, amount, fee, currency, state, received_at, attempts,
                                     next_attempt_at)
                                VALUES (:id, :tenant, :payment, :amount, :fee, :currency, :state, :receivedAt,
                                        :attempts, :next)
                                ON CONFLICT (id) DO NOTHING
                                """)
                        .param("id", chargeback.id())
                        .param("tenant", chargeback.tenant().value())
                        .param("payment", chargeback.payment().value())
                        .param("amount", chargeback.amount().amount())
                        .param("fee", chargeback.fee().amount())
                        .param("currency", chargeback.amount().currency().code())
                        .param("state", chargeback.state().name())
                        .param("receivedAt", timestamp(chargeback.receivedAt()))
                        .param("attempts", chargeback.attempts())
                        .param("next", timestamp(chargeback.nextAttemptAt()))
                        .update()
                == 1;
    }

    @Override
    public void save(Chargeback chargeback) {
        // Only while it is open: two workers may have done the same work.
        jdbc.sql("""
                        UPDATE chargeback SET state = :state, attempts = :attempts, next_attempt_at = :next
                        WHERE id = :id AND state = 'RECEIVED'
                        """)
                .param("state", chargeback.state().name())
                .param("attempts", chargeback.attempts())
                .param("next", timestamp(chargeback.nextAttemptAt()))
                .param("id", chargeback.id())
                .update();
    }

    @Override
    public List<Chargeback> claimDue(Instant now, Instant leaseUntil, int limit) {
        return everyTenant
                .jdbc()
                .sql("""
                        WITH due AS MATERIALIZED (
                            SELECT id FROM chargeback WHERE next_attempt_at <= :now
                            ORDER BY next_attempt_at LIMIT :limit FOR UPDATE SKIP LOCKED)
                        UPDATE chargeback SET next_attempt_at = :lease FROM due WHERE chargeback.id = due.id
                        RETURNING chargeback.*
                        """)
                .param("now", timestamp(now))
                .param("lease", timestamp(leaseUntil))
                .param("limit", limit)
                .query(JdbcChargebackStore::chargeback)
                .list();
    }

    private static Chargeback chargeback(ResultSet rs, int rowNum) throws SQLException {
        String currency = rs.getString("currency");
        return new Chargeback(
                rs.getObject("id", UUID.class),
                new TenantId(rs.getObject("tenant_id", UUID.class)),
                new PaymentId(rs.getObject("payment_id", UUID.class)),
                Money.of(rs.getLong("amount"), currency),
                Money.of(rs.getLong("fee"), currency),
                Chargeback.State.valueOf(rs.getString("state")),
                instant(rs, "received_at"),
                rs.getInt("attempts"),
                instant(rs, "next_attempt_at"));
    }
}
