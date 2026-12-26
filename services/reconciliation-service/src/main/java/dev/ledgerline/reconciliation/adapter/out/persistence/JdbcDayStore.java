package dev.ledgerline.reconciliation.adapter.out.persistence;

import static dev.ledgerline.reconciliation.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDayStore implements DayStore {

    private static final String SELECT = """
            SELECT day, state, started_at, finished_at, failure, file_sha256, file_lines, unresolved_payments
            FROM settlement_day WHERE tenant_id = :tenant
            """;

    private final JdbcClient jdbc;

    JdbcDayStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Day> find(TenantId tenant, LocalDate day) {
        return jdbc.sql(SELECT + " AND day = :day")
                .param("tenant", tenant.value())
                .param("day", day)
                .query(JdbcDayStore::day)
                .optional();
    }

    @Override
    public Optional<Day> first(TenantId tenant) {
        return jdbc.sql(SELECT + " ORDER BY day LIMIT 1")
                .param("tenant", tenant.value())
                .query(JdbcDayStore::day)
                .optional();
    }

    @Override
    public Optional<Day> last(TenantId tenant) {
        return latest(tenant, 1).stream().findFirst();
    }

    @Override
    public List<Day> latest(TenantId tenant, int limit) {
        return jdbc.sql(SELECT + " ORDER BY day DESC LIMIT :limit")
                .param("tenant", tenant.value())
                .param("limit", limit)
                .query(JdbcDayStore::day)
                .list();
    }

    @Override
    public void start(TenantId tenant, LocalDate day, Instant now) {
        update(jdbc.sql("""
                        INSERT INTO settlement_day (tenant_id, day, state, started_at)
                        VALUES (:tenant, :day, 'RUNNING', :now)
                        ON CONFLICT (tenant_id, day) DO UPDATE SET state = 'RUNNING', failure = NULL
                        WHERE settlement_day.state <> 'COMPLETED'
                        """).param("now", timestamp(now)), tenant, day);
    }

    @Override
    public void saveFile(TenantId tenant, LocalDate day, FileFacts file) {
        update(jdbc.sql("""
                        UPDATE settlement_day SET file_sha256 = :sha256, file_lines = :lines
                        WHERE tenant_id = :tenant AND day = :day AND file_sha256 IS NULL
                        """).param("sha256", file.sha256()).param("lines", file.lines()), tenant, day);
    }

    @Override
    public void fail(TenantId tenant, LocalDate day, String failure) {
        update(jdbc.sql("""
                        UPDATE settlement_day SET state = 'FAILED', failure = :failure
                        WHERE tenant_id = :tenant AND day = :day AND state = 'RUNNING'
                        """).param("failure", failure), tenant, day);
    }

    @Override
    public void complete(TenantId tenant, LocalDate day, int unresolvedPayments, Instant now) {
        long pending = jdbc.sql("""
                        SELECT count(*) FROM ledger_posting
                        WHERE tenant_id = :tenant AND day = :day AND purpose <> 'RESOLUTION' AND state <> 'POSTED'
                        """)
                .param("tenant", tenant.value())
                .param("day", day)
                .query(Long.class)
                .single();
        if (pending != 0) {
            throw new IllegalStateException(pending + " postings of " + day + " aren't in the ledger");
        }
        // The table's nothing_got_lost check refuses sums that don't work out.
        jdbc.sql("""
                        INSERT INTO settlement_total (tenant_id, day, currency, opening, booked, settled, parked, closing)
                        SELECT :tenant, :day, currency,
                               sum(opening), sum(booked), sum(settled), sum(parked), sum(closing)
                        FROM (
                            SELECT currency, closing AS opening, 0 AS booked, 0 AS settled, 0 AS parked, 0 AS closing
                            FROM settlement_total WHERE tenant_id = :tenant AND day = :before
                            UNION ALL
                            SELECT currency, 0, effect, 0, 0, 0
                            FROM book_item WHERE tenant_id = :tenant AND loaded_on = :day
                            UNION ALL
                            SELECT currency, 0, 0, effect, 0, 0
                            FROM settlement_line WHERE tenant_id = :tenant AND day = :day
                            UNION ALL
                            SELECT amount.currency, 0, 0, 0, amount.amount, 0
                            FROM ledger_posting posting JOIN break_amount amount USING (break_id)
                            WHERE posting.tenant_id = :tenant AND posting.day = :day AND posting.purpose = 'PARKING'
                            UNION ALL
                            SELECT currency, 0, 0, 0, 0, effect
                            FROM book_item WHERE tenant_id = :tenant AND state = 'OPEN'
                            UNION ALL
                            SELECT currency, 0, 0, 0, 0, -effect
                            FROM settlement_line WHERE tenant_id = :tenant AND state = 'OPEN'
                        ) part
                        GROUP BY currency
                        """)
                .param("tenant", tenant.value())
                .param("day", day)
                .param("before", day.minusDays(1))
                .update();
        update(jdbc.sql("""
                        UPDATE settlement_day
                        SET state = 'COMPLETED', finished_at = :now, unresolved_payments = :unresolved
                        WHERE tenant_id = :tenant AND day = :day AND state = 'RUNNING'
                        """).param("now", timestamp(now)).param("unresolved", unresolvedPayments), tenant, day);
    }

    private static void update(JdbcClient.StatementSpec statement, TenantId tenant, LocalDate day) {
        int changed =
                statement.param("tenant", tenant.value()).param("day", day).update();
        if (changed != 1) {
            throw new IllegalStateException("settlement day " + day + " of tenant " + tenant + " isn't as expected");
        }
    }

    private static Day day(ResultSet rs, int row) throws SQLException {
        String sha256 = rs.getString("file_sha256");
        return new Day(
                Columns.date(rs, "day"),
                State.valueOf(rs.getString("state")),
                Columns.instant(rs, "started_at"),
                Columns.instant(rs, "finished_at"),
                rs.getString("failure"),
                sha256 == null ? null : new FileFacts(sha256, rs.getInt("file_lines")),
                Columns.integer(rs, "unresolved_payments"));
    }
}
