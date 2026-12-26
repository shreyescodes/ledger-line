package dev.ledgerline.reconciliation.adapter.out.persistence;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcReportStore implements ReportStore {

    private final JdbcClient jdbc;

    JdbcReportStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Result result(TenantId tenant, LocalDate day) {
        int matched = of("""
                SELECT count(*) FROM settlement_line WHERE tenant_id = :tenant AND day = :day AND state = 'MATCHED'
                """, tenant, day).query(Integer.class).single();
        Map<Reason, Integer> breaks = new EnumMap<>(Reason.class);
        AtomicInteger open = new AtomicInteger();
        of("""
                SELECT reason, count(*) AS found, count(*) FILTER (WHERE state <> 'RESOLVED') AS open
                FROM settlement_break WHERE tenant_id = :tenant AND day = :day GROUP BY reason
                """, tenant, day).query(rs -> {
            breaks.put(Reason.valueOf(rs.getString("reason")), rs.getInt("found"));
            open.addAndGet(rs.getInt("open"));
        });
        List<Total> totals = of("""
                SELECT total.*, posting.ledger_transaction_id
                FROM settlement_total total
                LEFT JOIN ledger_posting posting ON posting.tenant_id = total.tenant_id
                     AND posting.reference = 'settlement-' || total.day || '-' || total.currency
                WHERE total.tenant_id = :tenant AND total.day = :day ORDER BY total.currency
                """, tenant, day)
                .query((rs, _) -> new Total(
                        CurrencyCode.of(rs.getString("currency")),
                        rs.getLong("opening"),
                        rs.getLong("booked"),
                        rs.getLong("settled"),
                        rs.getLong("parked"),
                        rs.getLong("closing"),
                        Columns.uuid(rs, "ledger_transaction_id")))
                .list();
        return new Result(matched, breaks, open.get(), totals);
    }

    private JdbcClient.StatementSpec of(String sql, TenantId tenant, LocalDate day) {
        return jdbc.sql(sql).param("tenant", tenant.value()).param("day", day);
    }
}
