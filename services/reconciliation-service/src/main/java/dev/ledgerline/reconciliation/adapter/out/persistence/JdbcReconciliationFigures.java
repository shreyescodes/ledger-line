package dev.ledgerline.reconciliation.adapter.out.persistence;

import static dev.ledgerline.reconciliation.adapter.out.persistence.Columns.instant;

import dev.ledgerline.reconciliation.application.ReconciliationFigures;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.tenancy.EveryTenant;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;

@Repository
class JdbcReconciliationFigures implements ReconciliationFigures {

    private final EveryTenant everyTenant;

    JdbcReconciliationFigures(EveryTenant everyTenant) {
        this.everyTenant = everyTenant;
    }

    @Override
    public Map<Reason, Open> openBreaks() {
        Map<Reason, Open> open = new EnumMap<>(Reason.class);
        everyTenant.jdbc().sql("""
                        SELECT reason, count(*) AS breaks, min(opened_at) AS oldest
                        FROM settlement_break WHERE state <> 'RESOLVED'
                        GROUP BY reason
                        """).query(rs -> {
            open.put(Reason.valueOf(rs.getString("reason")), new Open(rs.getInt("breaks"), instant(rs, "oldest")));
        });
        return open;
    }

    /** A tenant's days are done in order, so only the last one can be unfinished. */
    @Override
    public Optional<LocalDate> nextDay() {
        return everyTenant
                .jdbc()
                .sql("""
                        SELECT min(next) AS next FROM (
                            SELECT coalesce(min(day) FILTER (WHERE state <> 'COMPLETED'), max(day) + 1) AS next
                            FROM settlement_day GROUP BY tenant_id) AS tenant
                        """)
                .query((rs, _) -> Optional.ofNullable(rs.getObject("next", LocalDate.class)))
                .single();
    }
}
