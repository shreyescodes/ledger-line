package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.HoldStore;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldId;
import dev.ledgerline.ledger.domain.HoldStatus;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionId;
import dev.ledgerline.tenancy.EveryTenant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcHoldStore implements HoldStore {

    private static final String SELECT_HOLD = """
            SELECT id, tenant_id, account_id, currency, amount, status, reference, created_at, expires_at,
                   resolved_at, captured_by
            FROM hold
            WHERE tenant_id = :tenant AND id = :id
            """;

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;

    JdbcHoldStore(JdbcClient jdbc, EveryTenant everyTenant) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
    }

    @Override
    public void insert(Hold hold) {
        jdbc.sql("""
                        INSERT INTO hold
                            (id, tenant_id, account_id, currency, amount, status, reference, created_at, expires_at)
                        VALUES (:id, :tenant, :account, :currency, :amount, :status, :reference, :createdAt, :expiresAt)
                        """)
                .param("id", hold.id().value())
                .param("tenant", hold.tenantId().value())
                .param("account", hold.accountId().value())
                .param("currency", hold.amount().currency().code())
                .param("amount", hold.amount().amount())
                .param("status", hold.status().name())
                .param("reference", hold.reference())
                .param("createdAt", Timestamp.from(hold.createdAt()))
                .param("expiresAt", timestamp(hold.expiresAt()))
                .update();
    }

    @Override
    public Optional<Hold> find(TenantId tenant, HoldId hold) {
        return select(SELECT_HOLD, tenant, hold);
    }

    @Override
    public Optional<Hold> lock(TenantId tenant, HoldId hold) {
        return select(SELECT_HOLD + "FOR UPDATE", tenant, hold);
    }

    @Override
    public void saveResolution(Hold resolved) {
        jdbc.sql("""
                        UPDATE hold SET status = :status, resolved_at = :resolvedAt, captured_by = :capturedBy
                        WHERE id = :id
                        """)
                .param("status", resolved.status().name())
                .param("resolvedAt", timestamp(resolved.resolvedAt()))
                .param(
                        "capturedBy",
                        resolved.capturedBy() == null
                                ? null
                                : resolved.capturedBy().value())
                .param("id", resolved.id().value())
                .update();
    }

    @Override
    public List<DueHold> due(Instant now, int limit) {
        return everyTenant
                .jdbc()
                .sql("""
                        SELECT tenant_id, id FROM hold
                        WHERE status = 'ACTIVE' AND expires_at IS NOT NULL AND expires_at <= :now
                        ORDER BY expires_at
                        LIMIT :limit
                        """)
                .param("now", Timestamp.from(now))
                .param("limit", limit)
                .query((rs, n) -> new DueHold(
                        new TenantId(rs.getObject("tenant_id", UUID.class)),
                        new HoldId(rs.getObject("id", UUID.class))))
                .list();
    }

    private Optional<Hold> select(String sql, TenantId tenant, HoldId hold) {
        return jdbc.sql(sql)
                .param("tenant", tenant.value())
                .param("id", hold.value())
                .query(JdbcHoldStore::hold)
                .optional();
    }

    private static Hold hold(ResultSet rs, int rowNum) throws SQLException {
        UUID capturedBy = rs.getObject("captured_by", UUID.class);
        return new Hold(
                new HoldId(rs.getObject("id", UUID.class)),
                new TenantId(rs.getObject("tenant_id", UUID.class)),
                new AccountId(rs.getObject("account_id", UUID.class)),
                Money.of(rs.getLong("amount"), rs.getString("currency")),
                rs.getString("reference"),
                rs.getTimestamp("created_at").toInstant(),
                instant(rs.getTimestamp("expires_at")),
                HoldStatus.valueOf(rs.getString("status")),
                instant(rs.getTimestamp("resolved_at")),
                capturedBy == null ? null : new TransactionId(capturedBy));
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
