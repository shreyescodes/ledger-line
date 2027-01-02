package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.instant;
import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.payment.application.PaymentStore;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PaymentType;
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
class JdbcPaymentStore implements PaymentStore {

    /**
     * Takes the rows that the condition selects. SKIP LOCKED, so several workers each get different
     * ones. MATERIALIZED, so the limit is applied once, whatever plan Postgres picks.
     */
    private static final String CLAIM = """
            WITH due AS MATERIALIZED (
                SELECT id FROM payment WHERE next_attempt_at <= :now AND %s
                ORDER BY %s LIMIT :limit FOR UPDATE SKIP LOCKED)
            UPDATE payment SET next_attempt_at = :lease FROM due WHERE payment.id = due.id
            RETURNING payment.*
            """;

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;
    private final Traces traces;

    JdbcPaymentStore(JdbcClient jdbc, EveryTenant everyTenant, Traces traces) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
        this.traces = traces;
    }

    @Override
    public void insert(Payment payment) {
        PaymentTerms terms = payment.terms();
        jdbc.sql("""
                        INSERT INTO payment
                            (id, tenant_id, type, payer_account, payee_account, amount, fee, currency, refund_of,
                             reference, created_at, state, cause, state_since, cleared, attempts, next_attempt_at,
                             traceparent)
                        VALUES (:id, :tenant, :type, :payer, :payee, :amount, :fee, :currency, :refundOf,
                                :reference, :createdAt, :state, :cause, :stateSince, :cleared, :attempts, :next,
                                :trace)
                        """)
                .param("id", terms.id().value())
                .param("tenant", terms.tenant().value())
                .param("type", terms.type().name())
                .param("payer", terms.payer())
                .param("payee", terms.payee())
                .param("amount", terms.amount().amount())
                .param("fee", terms.fee().amount())
                .param("currency", terms.amount().currency().code())
                .param(
                        "refundOf",
                        terms.refundOf() == null ? null : terms.refundOf().value())
                .param("reference", terms.reference())
                .param("createdAt", timestamp(terms.createdAt()))
                .param("state", payment.state().name())
                .param("cause", payment.cause())
                .param("stateSince", timestamp(payment.stateSince()))
                .param("cleared", payment.cleared())
                .param("attempts", payment.attempts())
                .param("next", timestamp(payment.nextAttemptAt()))
                .param("trace", traces.current())
                .update();
    }

    @Override
    public Optional<Payment> find(PaymentId id) {
        return jdbc.sql("SELECT * FROM payment WHERE id = :id")
                .param("id", id.value())
                .query(JdbcPaymentStore::payment)
                .optional();
    }

    @Override
    public Optional<TenantId> tenantOf(PaymentId id) {
        return everyTenant
                .jdbc()
                .sql("SELECT tenant_id FROM payment WHERE id = :id")
                .param("id", id.value())
                .query((rs, _) -> new TenantId(rs.getObject("tenant_id", UUID.class)))
                .optional();
    }

    @Override
    public Optional<Payment> find(TenantId tenant, PaymentId id) {
        return jdbc.sql("SELECT * FROM payment WHERE tenant_id = :tenant AND id = :id")
                .param("tenant", tenant.value())
                .param("id", id.value())
                .query(JdbcPaymentStore::payment)
                .optional();
    }

    @Override
    public List<Payment> findByPspRef(TenantId tenant, String pspRef) {
        return jdbc.sql("SELECT * FROM payment WHERE tenant_id = :tenant AND psp_ref = :ref")
                .param("tenant", tenant.value())
                .param("ref", pspRef)
                .query(JdbcPaymentStore::payment)
                .list();
    }

    @Override
    public List<Payment> recent(TenantId tenant, PaymentState status, PaymentId before, int limit) {
        // Written into the statement, not bound: the index for failed payments covers only some states,
        // and Postgres can't use it in a plan that has to work for any state.
        String onlyStatus = status == null ? "" : "AND state = '" + status.name() + "'";
        return jdbc.sql("""
                        SELECT * FROM payment
                        WHERE tenant_id = :tenant AND (:before::uuid IS NULL OR id < :before) %s
                        ORDER BY id DESC LIMIT :limit
                        """.formatted(onlyStatus))
                .param("tenant", tenant.value())
                .param("before", before == null ? null : before.value())
                .param("limit", limit)
                .query(JdbcPaymentStore::payment)
                .list();
    }

    @Override
    public List<Payment> escalated(TenantId tenant, PaymentId after, int limit) {
        return jdbc.sql("""
                        SELECT * FROM payment
                        WHERE tenant_id = :tenant AND state = 'PSP_UNKNOWN' AND escalated_at IS NOT NULL
                          AND (:after::uuid IS NULL OR id > :after)
                        ORDER BY id LIMIT :limit
                        """)
                .param("tenant", tenant.value())
                .param("after", after == null ? null : after.value())
                .param("limit", limit)
                .query(JdbcPaymentStore::payment)
                .list();
    }

    /** MANDATORY: without a transaction around it, the lock would be gone before it is of any use. */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Payment> lock(PaymentId id) {
        return jdbc.sql("SELECT * FROM payment WHERE id = :id FOR UPDATE")
                .param("id", id.value())
                .query(JdbcPaymentStore::payment)
                .optional();
    }

    @Override
    public void save(Payment payment) {
        jdbc.sql("""
                        UPDATE payment
                        SET state = :state, cause = :cause, state_since = :stateSince, cleared = :cleared,
                            hold_id = :hold, psp_ref = :pspRef, transaction_id = :transaction, failure_code = :failure,
                            valid_until = :validUntil, attempts = :attempts, next_attempt_at = :next,
                            escalated_at = :escalated
                        WHERE id = :id
                        """)
                .param("state", payment.state().name())
                .param("cause", payment.cause())
                .param("stateSince", timestamp(payment.stateSince()))
                .param("cleared", payment.cleared())
                .param("hold", payment.holdId())
                .param("pspRef", payment.pspRef())
                .param("transaction", payment.transactionId())
                .param("failure", payment.failureCode())
                .param("validUntil", timestamp(payment.validUntil()))
                .param("attempts", payment.attempts())
                .param("next", timestamp(payment.nextAttemptAt()))
                .param("escalated", timestamp(payment.escalatedAt()))
                .param("id", payment.id().value())
                .update();
    }

    @Override
    public List<Transition> history(PaymentId id) {
        return jdbc.sql("""
                        SELECT from_state, to_state, cause, occurred_at FROM payment_transition
                        WHERE payment_id = :id ORDER BY seq
                        """)
                .param("id", id.value())
                .query((rs, _) -> {
                    String from = rs.getString("from_state");
                    return new Transition(
                            from == null ? null : PaymentState.valueOf(from),
                            PaymentState.valueOf(rs.getString("to_state")),
                            rs.getString("cause"),
                            instant(rs, "occurred_at"));
                })
                .list();
    }

    @Override
    public Returned returned(Payment payment) {
        return jdbc.sql("""
                        SELECT (SELECT coalesce(sum(amount), 0) FROM payment
                                WHERE tenant_id = :tenant AND refund_of = :id
                                  AND state NOT IN ('FAILED', 'COMPENSATING', 'COMPENSATED')) AS refunds,
                               (SELECT coalesce(sum(amount), 0) FROM chargeback
                                WHERE tenant_id = :tenant AND payment_id = :id) AS chargebacks
                        """)
                .param("tenant", payment.tenant().value())
                .param("id", payment.id().value())
                .query((rs, _) -> new Returned(rs.getLong("refunds"), rs.getLong("chargebacks")))
                .single();
    }

    @Override
    public Optional<Claimed> claim(PaymentId id, Instant now, Instant leaseUntil) {
        return jdbc.sql("""
                        UPDATE payment SET next_attempt_at = :lease
                        WHERE id = :id AND next_attempt_at <= :now
                        RETURNING *
                        """)
                .param("lease", timestamp(leaseUntil))
                .param("id", id.value())
                .param("now", timestamp(now))
                .query(JdbcPaymentStore::claimed)
                .optional();
    }

    @Override
    public List<Claimed> claimDue(Instant now, Instant leaseUntil, int limit) {
        return claim(
                everyTenant.jdbc().sql(CLAIM.formatted("state <> 'PENDING_PSP'", "next_attempt_at")),
                now,
                leaseUntil,
                limit);
    }

    @Override
    public List<Claimed> claimQueued(Instant now, Instant leaseUntil, int limit) {
        return claim(
                everyTenant.jdbc().sql(CLAIM.formatted("state = 'PENDING_PSP'", "created_at")), now, leaseUntil, limit);
    }

    @Override
    public List<Claimed> claimExpired(Instant now, Instant cutoff, Instant leaseUntil, int limit) {
        String expired = "state = 'PENDING_PSP' AND created_at <= :cutoff";
        return claim(
                everyTenant.jdbc().sql(CLAIM.formatted(expired, "created_at")).param("cutoff", timestamp(cutoff)),
                now,
                leaseUntil,
                limit);
    }

    private static List<Claimed> claim(JdbcClient.StatementSpec sql, Instant now, Instant leaseUntil, int limit) {
        return sql.param("now", timestamp(now))
                .param("lease", timestamp(leaseUntil))
                .param("limit", limit)
                .query(JdbcPaymentStore::claimed)
                .list();
    }

    private static Claimed claimed(ResultSet rs, int rowNum) throws SQLException {
        return new Claimed(payment(rs, rowNum), rs.getString("traceparent"));
    }

    private static Payment payment(ResultSet rs, int rowNum) throws SQLException {
        String currency = rs.getString("currency");
        UUID refundOf = rs.getObject("refund_of", UUID.class);
        PaymentTerms terms = new PaymentTerms(
                new PaymentId(rs.getObject("id", UUID.class)),
                new TenantId(rs.getObject("tenant_id", UUID.class)),
                PaymentType.valueOf(rs.getString("type")),
                rs.getObject("payer_account", UUID.class),
                rs.getObject("payee_account", UUID.class),
                Money.of(rs.getLong("amount"), currency),
                Money.of(rs.getLong("fee"), currency),
                refundOf == null ? null : new PaymentId(refundOf),
                rs.getString("reference"),
                instant(rs, "created_at"));
        return new Payment(
                terms,
                PaymentState.valueOf(rs.getString("state")),
                rs.getString("cause"),
                rs.getBoolean("cleared"),
                rs.getObject("hold_id", UUID.class),
                rs.getString("psp_ref"),
                rs.getObject("transaction_id", UUID.class),
                rs.getString("failure_code"),
                instant(rs, "valid_until"),
                instant(rs, "state_since"),
                rs.getInt("attempts"),
                instant(rs, "next_attempt_at"),
                instant(rs, "escalated_at"));
    }
}
