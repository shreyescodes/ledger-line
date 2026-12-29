package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.instant;

import dev.ledgerline.payment.application.PaymentFigures;
import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.tenancy.EveryTenant;
import java.util.EnumMap;
import java.util.Map;
import org.springframework.stereotype.Repository;

@Repository
class JdbcPaymentFigures implements PaymentFigures {

    private final EveryTenant everyTenant;

    JdbcPaymentFigures(EveryTenant everyTenant) {
        this.everyTenant = everyTenant;
    }

    /** The condition is the one of payment_open_idx, so finished payments are never read. */
    @Override
    public Map<PaymentState, Open> openPayments() {
        Map<PaymentState, Open> open = new EnumMap<>(PaymentState.class);
        everyTenant.jdbc().sql("""
                        SELECT state, count(*) AS payments, count(escalated_at) AS escalated, min(created_at) AS oldest
                        FROM payment WHERE state NOT IN ('COMPLETED', 'COMPENSATED', 'FAILED')
                        GROUP BY state
                        """).query(rs -> {
            open.put(
                    PaymentState.valueOf(rs.getString("state")),
                    new Open(rs.getInt("payments"), rs.getInt("escalated"), instant(rs, "oldest")));
        });
        return open;
    }

    @Override
    public Map<Incident.Kind, Integer> openIncidents() {
        Map<Incident.Kind, Integer> open = new EnumMap<>(Incident.Kind.class);
        everyTenant
                .jdbc()
                .sql("SELECT kind, count(*) AS incidents FROM incident WHERE resolved_at IS NULL GROUP BY kind")
                .query(rs -> {
                    open.put(Incident.Kind.valueOf(rs.getString("kind")), rs.getInt("incidents"));
                });
        return open;
    }
}
