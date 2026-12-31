package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.EntryId;
import dev.ledgerline.ledger.domain.PostedEntry;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.PostingPlan;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionId;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The SQL all three posting strategies share. Callers own the database transaction. */
@Component
class PostingSql {

    private static final String SELECT_BALANCES =
            BalanceRows.SELECT + "AND b.account_id IN (:ids) ORDER BY b.account_id ";

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final IdGenerator ids;
    private final Clock clock;

    PostingSql(JdbcClient jdbc, JdbcTemplate template, IdGenerator ids, Clock clock) {
        this.jdbc = jdbc;
        this.template = template;
        this.ids = ids;
        this.clock = clock;
    }

    /** Ids and timestamp for one posting, made once so a retried attempt writes the same values. */
    Identity newIdentity(TransactionDraft draft) {
        List<EntryId> entryIds = new ArrayList<>();
        for (int i = 0; i < draft.entries().size(); i++) {
            entryIds.add(new EntryId(ids.next()));
        }
        return new Identity(new TransactionId(ids.next()), entryIds, Instant.now(clock));
    }

    /**
     * Reads the balances a draft touches, in account-id order. With {@code lock}, each row is
     * locked as it is read; because the order is always the same, two postings can't deadlock.
     */
    Map<AccountId, AccountBalance> balances(TransactionDraft draft, boolean lock) {
        List<UUID> accountIds = new ArrayList<>(new TreeSet<>(
                draft.entries().stream().map(e -> e.account().value()).toList()));
        String sql = lock ? SELECT_BALANCES + "FOR UPDATE OF b" : SELECT_BALANCES;
        List<AccountBalance> rows = jdbc.sql(sql)
                .param("tenant", draft.tenantId().value())
                .param("ids", accountIds)
                .query(BalanceRows::map)
                .list();
        Map<AccountId, AccountBalance> byId = new HashMap<>();
        rows.forEach(balance -> byId.put(balance.accountId(), balance));
        return byId;
    }

    /** Flushes an ordered-lock posting in one statement while the balance rows are locked. */
    PostedTransaction writeLocked(TransactionDraft draft, PostingPlan plan, Identity identity) {
        return insertPosting(draft, plan, identity, true);
    }

    /** Inserts the transaction row and its entries after a strategy has written the balances. */
    PostedTransaction insert(TransactionDraft draft, PostingPlan plan, Identity identity) {
        return insertPosting(draft, plan, identity, false);
    }

    private PostedTransaction insertPosting(
            TransactionDraft draft, PostingPlan plan, Identity identity, boolean writeLockedBalances) {
        Timestamp recordedAt = Timestamp.from(identity.recordedAt());
        UUID tenant = draft.tenantId().value();
        List<Object> args = new ArrayList<>();
        String balances = "";
        String requireBalances = "";
        if (writeLockedBalances) {
            // All target rows were locked in order by balances(). A missing update must prevent a posting.
            String rows = parameterRows(plan.newBalances().size(), "(?::uuid, ?::bigint, ?::bigint, ?::bigint)");
            balances = """
                    changed_balances AS (
                        UPDATE account_balance AS b
                        SET raw_balance = next.raw, held = next.held, version = next.version, updated_at = ?
                        FROM (VALUES %s) AS next(account_id, raw, held, version)
                        WHERE b.account_id = next.account_id AND b.tenant_id = ?
                        RETURNING b.account_id
                    ),
                    """.formatted(rows);
            requireBalances = "WHERE (SELECT count(*) FROM changed_balances) = ?";
            args.add(recordedAt);
            for (AccountBalance balance : plan.newBalances().values()) {
                Collections.addAll(args, balance.accountId().value(), balance.raw(), balance.held(), balance.version());
            }
            args.add(tenant);
        }
        Collections.addAll(
                args, identity.transactionId().value(), tenant, draft.type().name(), draft.reference(), recordedAt);
        if (writeLockedBalances) {
            args.add(plan.newBalances().size());
        }

        List<PostedEntry> posted = new ArrayList<>();
        for (int i = 0; i < plan.entries().size(); i++) {
            PostingPlan.PlannedEntry planned = plan.entries().get(i);
            EntryDraft entry = planned.draft();
            EntryId entryId = identity.entryIds().get(i);
            Money amount = entry.amount();
            Collections.addAll(
                    args,
                    entryId.value(),
                    entry.account().value(),
                    amount.currency().code(),
                    entry.side().name(),
                    amount.amount(),
                    planned.accountSeq());
            posted.add(new PostedEntry(entryId, entry.account(), entry.side(), amount, planned.accountSeq()));
        }
        String rows = parameterRows(posted.size(), "(?::uuid, ?::uuid, ?::char(3), ?::text, ?::bigint, ?::bigint)");
        int inserted = template.update("""
                WITH %s
                posted AS (
                    INSERT INTO ledger_transaction (id, tenant_id, type, reference, recorded_at)
                    SELECT ?::uuid, ?::uuid, ?::text, ?::text, ?::timestamptz
                    %s
                    RETURNING id, tenant_id
                )
                INSERT INTO entry (id, tenant_id, transaction_id, account_id, currency, side, amount, account_seq)
                SELECT next.id, posted.tenant_id, posted.id, next.account_id, next.currency,
                       next.side, next.amount, next.account_seq
                FROM posted CROSS JOIN (VALUES %s) AS next(id, account_id, currency, side, amount, account_seq)
                """.formatted(balances, requireBalances, rows), args.toArray());
        if (inserted != posted.size()) {
            throw new IllegalStateException("a posting lost a balance row before writing its entries");
        }
        return new PostedTransaction(
                identity.transactionId(),
                draft.tenantId(),
                draft.type(),
                draft.reference(),
                identity.recordedAt(),
                posted);
    }

    private static String parameterRows(int count, String pattern) {
        return String.join(", ", Collections.nCopies(count, pattern));
    }

    /** Writes new balances without conditions: the caller already holds the rows' locks. */
    void updateBalances(PostingPlan plan, Identity identity) {
        Timestamp updatedAt = Timestamp.from(identity.recordedAt());
        List<Object[]> rows = new ArrayList<>();
        for (AccountBalance balance : plan.newBalances().values()) {
            rows.add(new Object[] {
                balance.raw(),
                balance.held(),
                balance.version(),
                updatedAt,
                balance.accountId().value()
            });
        }
        template.batchUpdate(
                "UPDATE account_balance SET raw_balance = ?, held = ?, version = ?, updated_at = ?"
                        + " WHERE account_id = ?",
                rows);
    }

    /**
     * Writes a new balance only if the row is still as it was {@code read}. The version covers
     * entries. Holds don't change the version, so what they reserve is compared too.
     *
     * @return false if another posting or hold got there first
     */
    boolean updateBalanceIfUnchanged(AccountBalance balance, AccountBalance read, Identity identity) {
        int updated = template.update(
                "UPDATE account_balance SET raw_balance = ?, held = ?, version = ?, updated_at = ?"
                        + " WHERE account_id = ? AND version = ? AND held = ?",
                balance.raw(),
                balance.held(),
                balance.version(),
                Timestamp.from(identity.recordedAt()),
                balance.accountId().value(),
                read.version(),
                read.held());
        return updated == 1;
    }

    record Identity(TransactionId transactionId, List<EntryId> entryIds, Instant recordedAt) {}
}
