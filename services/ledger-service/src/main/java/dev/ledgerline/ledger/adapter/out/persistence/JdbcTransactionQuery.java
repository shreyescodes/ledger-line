package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.RecordedTransaction;
import dev.ledgerline.ledger.application.TransactionPage;
import dev.ledgerline.ledger.application.TransactionQuery;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.Side;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionId;
import dev.ledgerline.ledger.domain.TransactionType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcTransactionQuery implements TransactionQuery {

    /** Picks the transactions first, so the limit counts them and not their entries. */
    private static final String WITH_ENTRIES = """
            WITH found AS MATERIALIZED (
                SELECT id, type, reference, recorded_at FROM ledger_transaction
                WHERE tenant_id = :tenant AND %s
                ORDER BY recorded_at, id
                LIMIT :limit)
            SELECT f.id, f.type, f.reference, f.recorded_at, e.account_id, a.type AS account_type,
                   e.side, e.amount, e.currency
            FROM found f
            JOIN entry e ON e.transaction_id = f.id
            JOIN account a ON a.id = e.account_id
            ORDER BY f.recorded_at, f.id, e.id
            """;

    private final JdbcClient jdbc;

    JdbcTransactionQuery(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public TransactionPage recorded(TenantId tenant, Instant from, Instant before, TransactionId after, int limit) {
        String cursor = after == null ? "" : " AND (recorded_at, id) > (:afterTime, :after)";
        JdbcClient.StatementSpec sql = jdbc.sql(
                        WITH_ENTRIES.formatted("recorded_at >= :from AND recorded_at < :before" + cursor))
                .param("tenant", tenant.value())
                .param("from", timestamp(from))
                .param("before", timestamp(before))
                // One more than asked for tells us whether another page exists.
                .param("limit", limit + 1);
        if (after != null) {
            sql = sql.param("after", after.value()).param("afterTime", recordedAt(tenant, after));
        }
        List<RecordedTransaction> rows = read(sql);
        if (rows.size() <= limit) {
            return new TransactionPage(rows, Optional.empty());
        }
        List<RecordedTransaction> page = rows.subList(0, limit);
        return new TransactionPage(page, Optional.of(page.getLast().id()));
    }

    /** Fails for an unknown cursor. An empty page would look as if there were nothing more. */
    private OffsetDateTime recordedAt(TenantId tenant, TransactionId cursor) {
        return jdbc.sql("SELECT recorded_at FROM ledger_transaction WHERE tenant_id = :tenant AND id = :id")
                .param("tenant", tenant.value())
                .param("id", cursor.value())
                .query(OffsetDateTime.class)
                .optional()
                .orElseThrow(
                        () -> new IllegalArgumentException("there is no transaction " + cursor + " to go on from"));
    }

    @Override
    public List<RecordedTransaction> withReference(TenantId tenant, String reference) {
        return read(jdbc.sql(WITH_ENTRIES.formatted("reference = :reference"))
                .param("tenant", tenant.value())
                .param("reference", reference)
                .param("limit", MAX_PAGE));
    }

    private static List<RecordedTransaction> read(JdbcClient.StatementSpec sql) {
        Map<UUID, RecordedTransaction> heads = new LinkedHashMap<>();
        Map<UUID, List<RecordedTransaction.Entry>> entries = new LinkedHashMap<>();
        sql.query(rs -> {
            UUID id = rs.getObject("id", UUID.class);
            if (!heads.containsKey(id)) {
                heads.put(id, head(rs));
                entries.put(id, new ArrayList<>());
            }
            entries.get(id).add(entry(rs));
        });
        return heads.entrySet().stream()
                .map(head -> new RecordedTransaction(
                        head.getValue().id(),
                        head.getValue().type(),
                        head.getValue().reference(),
                        head.getValue().recordedAt(),
                        entries.get(head.getKey())))
                .toList();
    }

    private static RecordedTransaction head(ResultSet rs) throws SQLException {
        return new RecordedTransaction(
                new TransactionId(rs.getObject("id", UUID.class)),
                TransactionType.valueOf(rs.getString("type")),
                rs.getString("reference"),
                rs.getTimestamp("recorded_at").toInstant(),
                List.of());
    }

    private static RecordedTransaction.Entry entry(ResultSet rs) throws SQLException {
        return new RecordedTransaction.Entry(
                new AccountId(rs.getObject("account_id", UUID.class)),
                AccountType.valueOf(rs.getString("account_type")),
                Side.valueOf(rs.getString("side")),
                Money.of(rs.getLong("amount"), rs.getString("currency")));
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
