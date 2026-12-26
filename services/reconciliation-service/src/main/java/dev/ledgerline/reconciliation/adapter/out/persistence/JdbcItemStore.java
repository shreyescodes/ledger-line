package dev.ledgerline.reconciliation.adapter.out.persistence;

import static dev.ledgerline.reconciliation.adapter.out.persistence.Columns.timestamp;
import static java.util.stream.Collectors.groupingBy;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.application.ItemStore;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.Candidates;
import dev.ledgerline.reconciliation.domain.Candidates.OpenLine;
import dev.ledgerline.reconciliation.domain.Finding;
import dev.ledgerline.reconciliation.domain.Finding.Broken;
import dev.ledgerline.reconciliation.domain.Finding.Matched;
import dev.ledgerline.reconciliation.domain.LinePosition;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Outlook;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcItemStore implements ItemStore {

    private static final UUID LOWEST = new UUID(0, 0);

    private final JdbcClient jdbc;
    /** For the same statement with many sets of values, in one round trip. */
    private final NamedParameterJdbcTemplate batch;

    JdbcItemStore(JdbcClient jdbc, NamedParameterJdbcTemplate batch) {
        this.jdbc = jdbc;
        this.batch = batch;
    }

    @Override
    public void addLines(TenantId tenant, List<SettlementLine> lines) {
        many(
                """
                INSERT INTO settlement_line (tenant_id, day, number, psp_ref, payment_id, type, amount, currency,
                                             effect, match_key, state)
                VALUES (:tenant, :day, :number, :pspRef, :paymentId, :type, :amount, :currency,
                        :effect, :key, 'OPEN')
                """,
                lines,
                line -> of(tenant, line)
                        .addValue("pspRef", line.pspRef())
                        .addValue("paymentId", line.paymentId())
                        .addValue("type", line.type().name())
                        .addValue("amount", line.amount().amount())
                        .addValue("currency", line.amount().currency().code())
                        .addValue("effect", line.effect().amount())
                        .addValue("key", line.key().value()));
    }

    @Override
    public void addBooks(TenantId tenant, LocalDate loadedOn, List<BookItem> books) {
        // Our own payouts and parkings move PSP_CLEARING too, but they are the answer, not a question.
        many(
                """
                INSERT INTO book_item (tenant_id, transaction_id, currency, recorded_at, loaded_on, reference, type,
                                       amount, effect, match_key, state)
                SELECT :tenant, :transaction, :currency, :recordedAt, :loadedOn, :reference, :type,
                       :amount, :effect, :key, 'OPEN'
                WHERE NOT EXISTS (SELECT 1 FROM ledger_posting
                                  WHERE tenant_id = :tenant AND reference = :reference
                                    AND ledger_transaction_id = :transaction)
                ON CONFLICT (tenant_id, transaction_id, currency) DO NOTHING
                """,
                books,
                book -> of(tenant, book)
                        .addValue("recordedAt", timestamp(book.recordedAt()))
                        .addValue("loadedOn", loadedOn)
                        .addValue("reference", book.reference())
                        .addValue("type", book.type().name())
                        .addValue("amount", book.amount().amount())
                        .addValue("effect", book.effect().amount())
                        .addValue("key", book.key().value()));
    }

    @Override
    public List<SettlementLine> linesWithoutBook(TenantId tenant, LinePosition after, int limit) {
        return jdbc.sql("""
                        SELECT * FROM settlement_line line
                        WHERE tenant_id = :tenant AND state = 'OPEN' AND (day, number) > (:day, :number)
                          AND NOT EXISTS (SELECT 1 FROM book_item book
                                          WHERE book.tenant_id = line.tenant_id AND book.match_key = line.match_key)
                        ORDER BY day, number LIMIT :limit
                        """)
                .param("tenant", tenant.value())
                .param("day", after == null ? LocalDate.EPOCH : after.day())
                .param("number", after == null ? 0 : after.number())
                .param("limit", limit)
                .query((rs, _) -> Columns.line(rs))
                .list();
    }

    @Override
    public void saveAnswers(TenantId tenant, LocalDate day, List<Answer> answers) {
        addBooks(
                tenant,
                day,
                answers.stream().flatMap(answer -> answer.books().stream()).toList());
        Function<Answer, SqlParameterSource> values = answer -> of(tenant, answer.line())
                .addValue("key", answer.key().value())
                .addValue("outlook", answer.outlook().name())
                .addValue("note", answer.note());
        many("""
                UPDATE settlement_line SET match_key = :key, outlook = :outlook, outlook_note = :note
                WHERE tenant_id = :tenant AND day = :day AND number = :number
                """, answers, values);
        many("""
                UPDATE settlement_break SET match_key = :key
                WHERE tenant_id = :tenant AND line_day = :day AND line_number = :number
                """, answers, values);
    }

    @Override
    public List<BookItem> onUsWithoutLine(TenantId tenant, UUID after, int limit) {
        return jdbc.sql("""
                        SELECT * FROM book_item book
                        WHERE tenant_id = :tenant AND state = 'OPEN' AND type = 'ON_US' AND transaction_id > :after
                          AND NOT EXISTS (SELECT 1 FROM settlement_line line
                                          WHERE line.tenant_id = book.tenant_id AND line.match_key = book.match_key)
                        ORDER BY transaction_id LIMIT :limit
                        """)
                .param("tenant", tenant.value())
                .param("after", after == null ? LOWEST : after)
                .param("limit", limit)
                .query((rs, _) -> Columns.book(rs))
                .list();
    }

    @Override
    public void ignore(TenantId tenant, List<BookItem> books) {
        exactly("""
                UPDATE book_item SET state = 'IGNORED'
                WHERE tenant_id = :tenant AND transaction_id = :transaction AND currency = :currency
                  AND state = 'OPEN' AND effect = 0
                """, books, book -> of(tenant, book));
    }

    @Override
    public List<Candidates> candidates(TenantId tenant, MatchKey after, int limit) {
        List<String> keys = jdbc.sql("""
                        (SELECT DISTINCT match_key FROM settlement_line
                         WHERE tenant_id = :tenant AND state = 'OPEN' AND match_key > :after
                         ORDER BY match_key LIMIT :limit)
                        UNION
                        (SELECT DISTINCT match_key FROM book_item
                         WHERE tenant_id = :tenant AND state = 'OPEN' AND match_key > :after
                         ORDER BY match_key LIMIT :limit)
                        ORDER BY match_key LIMIT :limit
                        """)
                .param("tenant", tenant.value())
                .param("after", after == null ? "" : after.value())
                .param("limit", limit)
                .query(String.class)
                .list();
        if (keys.isEmpty()) {
            return List.of();
        }
        Map<String, List<Keyed<OpenLine>>> lines = byKey("""
                SELECT * FROM settlement_line
                WHERE tenant_id = :tenant AND match_key IN (:keys) AND state = 'OPEN' ORDER BY day, number
                """, tenant, keys, rs -> {
            String outlook = rs.getString("outlook");
            return new OpenLine(
                    Columns.line(rs), outlook == null ? null : Outlook.valueOf(outlook), rs.getString("outlook_note"));
        });
        Map<String, List<Keyed<BookItem>>> books = byKey("""
                SELECT * FROM book_item
                WHERE tenant_id = :tenant AND match_key IN (:keys) AND state = 'OPEN'
                ORDER BY recorded_at, transaction_id
                """, tenant, keys, Columns::book);
        Set<String> paired = new HashSet<>(jdbc.sql("""
                        SELECT match_key FROM settlement_line
                        WHERE tenant_id = :tenant AND match_key IN (:keys) AND transaction_id IS NOT NULL
                        """)
                .param("tenant", tenant.value())
                .param("keys", keys)
                .query(String.class)
                .list());
        Map<Reason, Map<String, UUID>> givenUp = givenUp(tenant, keys);
        return keys.stream()
                .map(key -> new Candidates(
                        new MatchKey(key),
                        values(lines, key),
                        values(books, key),
                        paired.contains(key),
                        givenUp.get(Reason.MISSING_IN_PSP).get(key),
                        givenUp.get(Reason.MISSING_IN_LEDGER).get(key)))
                .toList();
    }

    private record Keyed<T>(String key, T value) {}

    private interface Mapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    private <T> Map<String, List<Keyed<T>>> byKey(String sql, TenantId tenant, List<String> keys, Mapper<T> mapper) {
        return jdbc
                .sql(sql)
                .param("tenant", tenant.value())
                .param("keys", keys)
                .query((rs, _) -> new Keyed<>(rs.getString("match_key"), mapper.map(rs)))
                .list()
                .stream()
                .collect(groupingBy(Keyed::key));
    }

    private static <T> List<T> values(Map<String, List<Keyed<T>>> all, String key) {
        return all.getOrDefault(key, List.of()).stream().map(Keyed::value).toList();
    }

    private Map<Reason, Map<String, UUID>> givenUp(TenantId tenant, List<String> keys) {
        Map<Reason, Map<String, UUID>> breaks = new HashMap<>();
        breaks.put(Reason.MISSING_IN_PSP, new HashMap<>());
        breaks.put(Reason.MISSING_IN_LEDGER, new HashMap<>());
        jdbc.sql("""
                        SELECT reason, match_key, id FROM settlement_break
                        WHERE tenant_id = :tenant AND match_key IN (:keys)
                          AND reason IN ('MISSING_IN_PSP', 'MISSING_IN_LEDGER')
                        ORDER BY id
                        """).param("tenant", tenant.value()).param("keys", keys).query(rs -> {
            breaks.get(Reason.valueOf(rs.getString("reason"))).put(rs.getString("match_key"), Columns.uuid(rs, "id"));
        });
        return breaks;
    }

    @Override
    public void matched(TenantId tenant, List<Matched> pairs) {
        close(tenant, "MATCHED", pairs);
    }

    @Override
    public void broken(TenantId tenant, List<Broken> findings) {
        close(tenant, "BROKEN", findings);
    }

    private void close(TenantId tenant, String state, List<? extends Finding> findings) {
        exactly(
                """
                UPDATE settlement_line SET state = :state, transaction_id = :transaction
                WHERE tenant_id = :tenant AND day = :day AND number = :number AND state = 'OPEN'
                """,
                findings.stream().filter(finding -> finding.line() != null).toList(),
                finding -> of(tenant, finding.line())
                        .addValue("state", state)
                        .addValue(
                                "transaction",
                                finding.book() == null ? null : finding.book().transactionId()));
        exactly(
                """
                UPDATE book_item SET state = :state
                WHERE tenant_id = :tenant AND transaction_id = :transaction AND currency = :currency
                  AND state = 'OPEN'
                """,
                findings.stream().map(Finding::book).filter(Objects::nonNull).toList(),
                book -> of(tenant, book).addValue("state", state));
    }

    @Override
    public boolean hasLineFor(TenantId tenant, UUID payment) {
        return jdbc.sql("""
                        SELECT EXISTS (SELECT 1 FROM settlement_line
                                       WHERE tenant_id = :tenant AND match_key IN (:keys))
                        """)
                .param("tenant", tenant.value())
                .param(
                        "keys",
                        MatchKey.ofPayment(payment).stream()
                                .map(MatchKey::value)
                                .toList())
                .query(Boolean.class)
                .single();
    }

    @Override
    public List<Money> net(TenantId tenant, LocalDate day) {
        return jdbc.sql("""
                        SELECT currency, sum(effect)::bigint AS net FROM settlement_line
                        WHERE tenant_id = :tenant AND day = :day GROUP BY currency ORDER BY currency
                        """)
                .param("tenant", tenant.value())
                .param("day", day)
                .query((rs, _) -> Money.of(rs.getLong("net"), rs.getString("currency")))
                .list();
    }

    private static MapSqlParameterSource of(TenantId tenant, SettlementLine line) {
        return new MapSqlParameterSource("tenant", tenant.value())
                .addValue("day", line.day())
                .addValue("number", line.number());
    }

    private static MapSqlParameterSource of(TenantId tenant, BookItem book) {
        return new MapSqlParameterSource("tenant", tenant.value())
                .addValue("transaction", book.transactionId())
                .addValue("currency", book.amount().currency().code());
    }

    private <T> int[] many(String sql, Collection<T> values, Function<T, SqlParameterSource> toParameters) {
        if (values.isEmpty()) {
            return new int[0];
        }
        return batch.batchUpdate(sql, values.stream().map(toParameters).toArray(SqlParameterSource[]::new));
    }

    /** Each one has to change its row. If not, somebody else is working on the same day. */
    private <T> void exactly(String sql, Collection<T> values, Function<T, SqlParameterSource> toParameters) {
        for (int changed : many(sql, values, toParameters)) {
            if (changed != 1) {
                throw new IllegalStateException("an item that was open isn't any more");
            }
        }
    }
}
