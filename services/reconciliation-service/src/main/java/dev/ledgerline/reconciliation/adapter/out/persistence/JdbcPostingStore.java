package dev.ledgerline.reconciliation.adapter.out.persistence;

import static dev.ledgerline.reconciliation.adapter.out.persistence.Columns.timestamp;
import static java.util.stream.Collectors.groupingBy;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.application.PostingStore;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.Posting.Entry;
import dev.ledgerline.reconciliation.domain.Posting.Purpose;
import dev.ledgerline.reconciliation.domain.Side;
import dev.ledgerline.reconciliation.domain.SystemAccount;
import dev.ledgerline.reconciliation.domain.TenantId;
import dev.ledgerline.tenancy.EveryTenant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcPostingStore implements PostingStore {

    private static final UUID LOWEST = new UUID(0, 0);

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;

    JdbcPostingStore(JdbcClient jdbc, EveryTenant everyTenant) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
    }

    @Override
    public void add(Posting posting, Instant now) {
        int added = jdbc.sql("""
                        INSERT INTO ledger_posting (id, tenant_id, day, purpose, reference, break_id, state, created_at)
                        VALUES (:id, :tenant, :day, :purpose, :reference, :breakId, 'PENDING', :now)
                        ON CONFLICT (tenant_id, reference) DO NOTHING
                        """)
                .param("id", posting.id())
                .param("tenant", posting.tenant().value())
                .param("day", posting.day())
                .param("purpose", posting.purpose().name())
                .param("reference", posting.reference())
                .param("breakId", posting.breakId())
                .param("now", timestamp(now))
                .update();
        if (added == 0) {
            return;
        }
        int position = 0;
        for (Entry entry : posting.entries()) {
            position++;
            jdbc.sql("""
                            INSERT INTO ledger_posting_entry (posting_id, position, system_account, account_id, side,
                                                              amount, currency)
                            VALUES (:posting, :position, :own, :account, :side, :amount, :currency)
                            """)
                    .param("posting", posting.id())
                    .param("position", position)
                    .param("own", entry.account() instanceof AccountRef.Own(SystemAccount type) ? type.name() : null)
                    .param("account", entry.account() instanceof AccountRef.ById(UUID id) ? id : null)
                    .param("side", entry.side().name())
                    .param("amount", entry.amount().amount())
                    .param("currency", entry.amount().currency().code())
                    .update();
        }
    }

    @Override
    public List<Posting> pendingForRun(TenantId tenant, LocalDate day, UUID after, int limit) {
        return query(
                jdbc,
                """
                        SELECT * FROM ledger_posting
                        WHERE tenant_id = :tenant AND day = :day AND state = 'PENDING' AND purpose <> 'RESOLUTION'
                          AND id > :after
                        ORDER BY id LIMIT :limit
                        """,
                Map.of("tenant", tenant.value(), "day", day, "after", after == null ? LOWEST : after, "limit", limit));
    }

    @Override
    public List<Posting> pendingResolutions(Instant createdBefore, int limit) {
        return query(everyTenant.jdbc(), """
                        SELECT * FROM ledger_posting
                        WHERE state = 'PENDING' AND purpose = 'RESOLUTION' AND created_at <= :before
                        ORDER BY id LIMIT :limit
                        """, Map.of("before", timestamp(createdBefore), "limit", limit));
    }

    @Override
    public boolean posted(UUID posting, UUID ledgerTransaction, Instant now) {
        return jdbc.sql("""
                                UPDATE ledger_posting
                                SET state = 'POSTED', ledger_transaction_id = :transaction, finished_at = :now
                                WHERE id = :id AND state = 'PENDING'
                                """)
                        .param("transaction", ledgerTransaction)
                        .param("now", timestamp(now))
                        .param("id", posting)
                        .update()
                == 1;
    }

    @Override
    public boolean refused(UUID posting, String refusal, Instant now) {
        return jdbc.sql("""
                                UPDATE ledger_posting SET state = 'REFUSED', refusal = :refusal, finished_at = :now
                                WHERE id = :id AND state = 'PENDING'
                                """)
                        .param("refusal", refusal)
                        .param("now", timestamp(now))
                        .param("id", posting)
                        .update()
                == 1;
    }

    /** Whoever {@code database} is also reads the entries. */
    private static List<Posting> query(JdbcClient database, String sql, Map<String, ?> values) {
        List<Posting> withoutEntries = database.sql(sql)
                .params(values)
                .query(JdbcPostingStore::posting)
                .list();
        if (withoutEntries.isEmpty()) {
            return List.of();
        }
        record Of(UUID posting, Entry entry) {}
        Map<UUID, List<Of>> entries = database
                .sql("SELECT * FROM ledger_posting_entry WHERE posting_id IN (:ids) ORDER BY posting_id, position")
                .param("ids", withoutEntries.stream().map(Posting::id).toList())
                .query((rs, _) -> new Of(Columns.uuid(rs, "posting_id"), entry(rs)))
                .list()
                .stream()
                .collect(groupingBy(Of::posting));
        return withoutEntries.stream()
                .map(posting -> new Posting(
                        posting.id(),
                        posting.tenant(),
                        posting.day(),
                        posting.purpose(),
                        posting.reference(),
                        posting.breakId(),
                        entries.get(posting.id()).stream().map(Of::entry).toList()))
                .toList();
    }

    private static Posting posting(ResultSet rs, int row) throws SQLException {
        return new Posting(
                Columns.uuid(rs, "id"),
                new TenantId(Columns.uuid(rs, "tenant_id")),
                Columns.date(rs, "day"),
                Purpose.valueOf(rs.getString("purpose")),
                rs.getString("reference"),
                Columns.uuid(rs, "break_id"),
                List.of());
    }

    private static Entry entry(ResultSet rs) throws SQLException {
        String own = rs.getString("system_account");
        AccountRef account = own == null
                ? new AccountRef.ById(Columns.uuid(rs, "account_id"))
                : new AccountRef.Own(SystemAccount.valueOf(own));
        return new Entry(
                account, Side.valueOf(rs.getString("side")), Money.of(rs.getLong("amount"), rs.getString("currency")));
    }
}
