package dev.ledgerline.reconciliation.adapter.out.persistence;

import static dev.ledgerline.reconciliation.adapter.out.persistence.Columns.timestamp;
import static java.util.stream.Collectors.groupingBy;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.application.BreakStore;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.ItemType;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.SettlementBreak.Decision;
import dev.ledgerline.reconciliation.domain.SettlementBreak.State;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcBreakStore implements BreakStore {

    private static final UUID LOWEST = new UUID(0, 0);

    private static final String SELECT = """
            SELECT brk.*,
                   line.psp_ref, line.payment_id, line.type AS line_type, line.amount AS line_amount,
                   line.currency AS line_currency,
                   book.type AS book_type, book.reference, book.amount AS book_amount, book.effect AS book_effect,
                   book.match_key AS book_key, book.recorded_at
            FROM settlement_break brk
            LEFT JOIN settlement_line line ON line.tenant_id = brk.tenant_id
                 AND line.day = brk.line_day AND line.number = brk.line_number
            LEFT JOIN book_item book ON book.tenant_id = brk.tenant_id
                 AND book.transaction_id = brk.transaction_id AND book.currency = brk.book_currency
            WHERE brk.tenant_id = :tenant
            """;

    private final JdbcClient jdbc;

    JdbcBreakStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void open(SettlementBreak found, BreakEvent event) {
        jdbc.sql("""
                        INSERT INTO settlement_break (id, tenant_id, day, reason, state, match_key, line_day,
                                                      line_number, transaction_id, book_currency, explanation,
                                                      related_break_id, opened_at)
                        VALUES (:id, :tenant, :day, :reason, :state, :key, :lineDay, :lineNumber, :transaction,
                                :bookCurrency, :explanation, :related, :openedAt)
                        """)
                .param("id", found.id())
                .param("tenant", found.tenant().value())
                .param("day", found.day())
                .param("reason", found.reason().name())
                .param("state", found.state().name())
                .param("key", found.key().value())
                .param("lineDay", found.line() == null ? null : found.line().day())
                .param("lineNumber", found.line() == null ? null : found.line().number())
                .param("transaction", found.book() == null ? null : found.book().transactionId())
                .param("bookCurrency", bookCurrency(found))
                .param("explanation", found.explanation())
                .param("related", found.related())
                .param("openedAt", timestamp(found.openedAt()))
                .update();
        addAmounts(found);
        addEvent(found.id(), event);
    }

    @Override
    public void update(SettlementBreak changed, BreakEvent event) {
        Decision decision = changed.decision();
        int updated = jdbc.sql("""
                        UPDATE settlement_break
                        SET reason = :reason, state = :state, line_day = :lineDay, line_number = :lineNumber,
                            transaction_id = :transaction, book_currency = :bookCurrency, explanation = :explanation,
                            related_break_id = :related, resolution = :resolution, resolved_by = :by,
                            resolution_note = :note, resolved_at = :at
                        WHERE id = :id AND tenant_id = :tenant AND state <> 'RESOLVED'
                        """)
                .param("reason", changed.reason().name())
                .param("state", changed.state().name())
                .param("lineDay", changed.line() == null ? null : changed.line().day())
                .param(
                        "lineNumber",
                        changed.line() == null ? null : changed.line().number())
                .param(
                        "transaction",
                        changed.book() == null ? null : changed.book().transactionId())
                .param("bookCurrency", bookCurrency(changed))
                .param("explanation", changed.explanation())
                .param("related", changed.related())
                .param("resolution", decision == null ? null : decision.resolution())
                .param("by", decision == null ? null : decision.by())
                .param("note", decision == null ? null : decision.note())
                .param("at", decision == null ? null : timestamp(decision.at()))
                .param("id", changed.id())
                .param("tenant", changed.tenant().value())
                .update();
        if (updated != 1) {
            throw new IllegalStateException("break " + changed.id() + " was resolved in the meantime");
        }
        addAmounts(changed);
        addEvent(changed.id(), event);
    }

    private static String bookCurrency(SettlementBreak found) {
        return found.book() == null ? null : found.book().amount().currency().code();
    }

    /** Only a TIMING_DIFF that turns into something else gets its amounts later. */
    private void addAmounts(SettlementBreak found) {
        for (Money amount : found.parked()) {
            jdbc.sql("""
                            INSERT INTO break_amount (break_id, currency, amount) VALUES (:id, :currency, :amount)
                            ON CONFLICT DO NOTHING
                            """)
                    .param("id", found.id())
                    .param("currency", amount.currency().code())
                    .param("amount", amount.amount())
                    .update();
        }
    }

    @Override
    public void addEvent(UUID breakId, BreakEvent event) {
        jdbc.sql("""
                        INSERT INTO break_event (break_id, at, actor, kind, reason, note)
                        VALUES (:id, :at, :actor, :kind, :reason, :note)
                        """)
                .param("id", breakId)
                .param("at", timestamp(event.at()))
                .param("actor", event.actor())
                .param("kind", event.kind().name())
                .param("reason", event.reason().name())
                .param("note", event.note())
                .update();
    }

    @Override
    public Optional<SettlementBreak> find(TenantId tenant, UUID id) {
        return query(jdbc.sql(SELECT + " AND brk.id = :id").param("id", id), tenant).stream()
                .findFirst();
    }

    @Override
    public Optional<SettlementBreak> lock(TenantId tenant, UUID id) {
        return query(jdbc.sql(SELECT + " AND brk.id = :id FOR UPDATE OF brk").param("id", id), tenant).stream()
                .findFirst();
    }

    @Override
    public List<SettlementBreak> waiting(TenantId tenant, Collection<MatchKey> keys) {
        if (keys.isEmpty()) {
            return List.of();
        }
        String sql = SELECT + " AND brk.match_key IN (:keys) AND brk.reason = 'TIMING_DIFF' AND brk.state = 'OPEN'";
        return query(
                jdbc.sql(sql).param("keys", keys.stream().map(MatchKey::value).toList()), tenant);
    }

    @Override
    public List<SettlementBreak> list(TenantId tenant, Filter filter) {
        String sql = SELECT + """
                 AND brk.id > :after
                 AND (:state::text IS NULL OR brk.state = :state)
                 AND (:reason::text IS NULL OR brk.reason = :reason)
                 AND (:day::date IS NULL OR brk.day = :day)
                ORDER BY brk.id LIMIT :limit
                """;
        return query(
                jdbc.sql(sql)
                        .param("after", filter.after() == null ? LOWEST : filter.after())
                        .param(
                                "state",
                                filter.state() == null ? null : filter.state().name())
                        .param(
                                "reason",
                                filter.reason() == null ? null : filter.reason().name())
                        .param("day", filter.day())
                        .param("limit", filter.limit()),
                tenant);
    }

    @Override
    public List<BreakEvent> history(UUID breakId) {
        return jdbc.sql("SELECT * FROM break_event WHERE break_id = :id ORDER BY id")
                .param("id", breakId)
                .query((rs, _) -> new BreakEvent(
                        Columns.instant(rs, "at"),
                        rs.getString("actor"),
                        BreakEvent.Kind.valueOf(rs.getString("kind")),
                        Reason.valueOf(rs.getString("reason")),
                        rs.getString("note")))
                .list();
    }

    /** A break as its own row has it, without its amounts. */
    private record Row(SettlementBreak found) {

        SettlementBreak with(List<Money> parked) {
            return new SettlementBreak(
                    found.id(),
                    found.tenant(),
                    found.day(),
                    found.reason(),
                    found.state(),
                    found.key(),
                    found.line(),
                    found.book(),
                    parked,
                    found.explanation(),
                    found.related(),
                    found.openedAt(),
                    found.decision());
        }
    }

    private List<SettlementBreak> query(JdbcClient.StatementSpec statement, TenantId tenant) {
        List<Row> rows = statement
                .param("tenant", tenant.value())
                .query((rs, _) -> row(tenant, rs))
                .list();
        if (rows.isEmpty()) {
            return List.of();
        }
        record Parked(UUID breakId, Money amount) {}
        Map<UUID, List<Parked>> parked = jdbc
                .sql("SELECT * FROM break_amount WHERE break_id IN (:ids) ORDER BY currency")
                .param("ids", rows.stream().map(row -> row.found().id()).toList())
                .query((rs, _) -> new Parked(
                        Columns.uuid(rs, "break_id"), Money.of(rs.getLong("amount"), rs.getString("currency"))))
                .list()
                .stream()
                .collect(groupingBy(Parked::breakId));
        return rows.stream()
                .map(row -> row.with(parked.getOrDefault(row.found().id(), List.of()).stream()
                        .map(Parked::amount)
                        .toList()))
                .toList();
    }

    private static Row row(TenantId tenant, ResultSet rs) throws SQLException {
        String resolution = rs.getString("resolution");
        Decision decision = resolution == null
                ? null
                : new Decision(
                        resolution,
                        rs.getString("resolved_by"),
                        rs.getString("resolution_note"),
                        Columns.instant(rs, "resolved_at"));
        return new Row(new SettlementBreak(
                Columns.uuid(rs, "id"),
                tenant,
                Columns.date(rs, "day"),
                Reason.valueOf(rs.getString("reason")),
                State.valueOf(rs.getString("state")),
                new MatchKey(rs.getString("match_key")),
                line(rs),
                book(rs),
                List.of(),
                rs.getString("explanation"),
                Columns.uuid(rs, "related_break_id"),
                Columns.instant(rs, "opened_at"),
                decision));
    }

    private static SettlementLine line(ResultSet rs) throws SQLException {
        if (rs.getObject("line_number") == null) {
            return null;
        }
        return new SettlementLine(
                Columns.date(rs, "line_day"),
                rs.getInt("line_number"),
                rs.getString("psp_ref"),
                Columns.uuid(rs, "payment_id"),
                ItemType.valueOf(rs.getString("line_type")),
                Money.of(rs.getLong("line_amount"), rs.getString("line_currency")));
    }

    private static BookItem book(ResultSet rs) throws SQLException {
        String currency = rs.getString("book_currency");
        if (currency == null) {
            return null;
        }
        return new BookItem(
                Columns.uuid(rs, "transaction_id"),
                ItemType.valueOf(rs.getString("book_type")),
                rs.getString("reference"),
                Money.of(rs.getLong("book_amount"), currency),
                Money.of(rs.getLong("book_effect"), currency),
                new MatchKey(rs.getString("book_key")),
                Columns.instant(rs, "recorded_at"));
    }
}
