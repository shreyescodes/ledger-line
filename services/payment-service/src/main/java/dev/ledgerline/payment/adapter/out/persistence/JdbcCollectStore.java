package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.instant;
import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.CollectStore;
import dev.ledgerline.payment.domain.CollectId;
import dev.ledgerline.payment.domain.CollectRequest;
import dev.ledgerline.payment.domain.CollectStatus;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.tenancy.EveryTenant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcCollectStore implements CollectStore {

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;

    JdbcCollectStore(JdbcClient jdbc, EveryTenant everyTenant) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
    }

    @Override
    public void insert(CollectRequest request) {
        jdbc.sql("""
                        INSERT INTO collect_request
                            (id, tenant_id, payer_address, payer_account, payee_account, amount, currency, reference,
                             created_at, expires_at, state, state_since)
                        VALUES (:id, :tenant, :address, :payer, :payee, :amount, :currency, :reference,
                                :createdAt, :expiresAt, :state, :since)
                        """)
                .param("id", request.id().value())
                .param("tenant", request.tenant().value())
                .param("address", request.payerAddress())
                .param("payer", request.payer())
                .param("payee", request.payee())
                .param("amount", request.amount().amount())
                .param("currency", request.amount().currency().code())
                .param("reference", request.reference())
                .param("createdAt", timestamp(request.createdAt()))
                .param("expiresAt", timestamp(request.expiresAt()))
                .param("state", request.status().label())
                .param("since", timestamp(request.statusSince()))
                .update();
    }

    @Override
    public Optional<CollectRequest> find(TenantId tenant, CollectId id) {
        return jdbc.sql("SELECT * FROM collect_request WHERE tenant_id = :tenant AND id = :id")
                .param("tenant", tenant.value())
                .param("id", id.value())
                .query(JdbcCollectStore::request)
                .optional();
    }

    /** MANDATORY: without a transaction around it, the lock would be gone before it is of any use. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<CollectRequest> lock(TenantId tenant, CollectId id) {
        return jdbc.sql("SELECT * FROM collect_request WHERE tenant_id = :tenant AND id = :id FOR UPDATE")
                .param("tenant", tenant.value())
                .param("id", id.value())
                .query(JdbcCollectStore::request)
                .optional();
    }

    @Override
    public void saveStatus(CollectRequest request) {
        jdbc.sql("""
                        UPDATE collect_request SET state = :state, state_since = :since, payment_id = :payment
                        WHERE id = :id
                        """)
                .param("state", request.status().label())
                .param("since", timestamp(request.statusSince()))
                .param(
                        "payment",
                        request.payment() == null ? null : request.payment().value())
                .param("id", request.id().value())
                .update();
    }

    @Override
    public List<CollectRequest> open(TenantId tenant, UUID payer, Instant now, CollectId after, int limit) {
        return jdbc.sql("""
                        SELECT * FROM collect_request
                        WHERE tenant_id = :tenant AND payer_account = :payer AND state = 'REQUESTED'
                          AND expires_at > :now AND (:after::uuid IS NULL OR id > :after)
                        ORDER BY id LIMIT :limit
                        """)
                .param("tenant", tenant.value())
                .param("payer", payer)
                .param("now", timestamp(now))
                .param("after", after == null ? null : after.value())
                .param("limit", limit)
                .query(JdbcCollectStore::request)
                .list();
    }

    @Override
    public List<Overdue> overdue(Instant now, int limit) {
        return everyTenant
                .jdbc()
                .sql("""
                        SELECT tenant_id, id FROM collect_request
                        WHERE state = 'REQUESTED' AND expires_at <= :now
                        ORDER BY expires_at LIMIT :limit
                        """)
                .param("now", timestamp(now))
                .param("limit", limit)
                .query((rs, _) -> new Overdue(
                        new TenantId(rs.getObject("tenant_id", UUID.class)),
                        new CollectId(rs.getObject("id", UUID.class))))
                .list();
    }

    private static CollectRequest request(ResultSet rs, int rowNum) throws SQLException {
        return new CollectRequest(
                new CollectId(rs.getObject("id", UUID.class)),
                new TenantId(rs.getObject("tenant_id", UUID.class)),
                rs.getObject("payer_address", UUID.class),
                rs.getObject("payer_account", UUID.class),
                rs.getObject("payee_account", UUID.class),
                Money.of(rs.getLong("amount"), rs.getString("currency")),
                rs.getString("reference"),
                instant(rs, "created_at"),
                instant(rs, "expires_at"),
                status(rs));
    }

    private static CollectStatus status(ResultSet rs) throws SQLException {
        Instant since = instant(rs, "state_since");
        String state = rs.getString("state");
        return switch (state) {
            case "REQUESTED" -> new CollectStatus.Requested();
            case "APPROVED" -> new CollectStatus.Approved(new PaymentId(rs.getObject("payment_id", UUID.class)), since);
            case "DECLINED" -> new CollectStatus.Declined(since);
            case "EXPIRED" -> new CollectStatus.Expired(since);
            default -> throw new IllegalStateException("a collect request can't be " + state);
        };
    }
}
