package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.PostingOptions;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** The SQL all three posting strategies share. Callers own the database transaction. */
@Component
class PostingSql {

    private static final String IN_ORDER = " ORDER BY b.account_id";
    private static final String LOCKED = " FOR UPDATE OF b";
    private static final String SELECT_BALANCES = BalanceRows.SELECT + "AND b.account_id IN (:ids)" + IN_ORDER;

    /** Reads the chosen part in place of an account that has parts. An account that lacks it stays itself. */
    private static final String SELECT_BALANCES_OF_PARTS = """
            SELECT b.account_id, b.tenant_id, a.type, b.currency, b.raw_balance, b.held, b.version,
                   a.part_of, a.part
            FROM account_balance b
            JOIN account a ON a.id = b.account_id
            WHERE b.tenant_id = :tenant
              AND b.account_id = ANY (ARRAY(
                    SELECT coalesce(p.id, named.id)
                    FROM unnest(ARRAY[:ids]::uuid[]) AS named (id)
                    LEFT JOIN account p
                           ON p.part_of = named.id AND p.part = :part AND named.id IS DISTINCT FROM :held::uuid))
            """ + IN_ORDER;

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final IdGenerator ids;
    private final Clock clock;
    private final int feeParts;

    PostingSql(JdbcClient jdbc, JdbcTemplate template, IdGenerator ids, Clock clock, PostingOptions options) {
        this.jdbc = jdbc;
        this.template = template;
        this.ids = ids;
        this.clock = clock;
        this.feeParts = options.feeParts();
    }

    /** Ids, timestamp and part for one posting, made once so a retried attempt writes the same values. */
    Identity newIdentity(TransactionDraft draft) {
        List<EntryId> entryIds = new ArrayList<>();
        for (int i = 0; i < draft.entries().size(); i++) {
            entryIds.add(new EntryId(ids.next()));
        }
        int part = feeParts == 1 ? 0 : ThreadLocalRandom.current().nextInt(feeParts);
        return new Identity(new TransactionId(ids.next()), entryIds, Instant.now(clock), part);
    }

    /**
     * Reads the balances a draft touches, in account-id order. With {@code lock}, each row is
     * locked as it is read; because the order is always the same, two postings can't deadlock.
     *
     * <p>An account that has parts is replaced by the one this posting drew (ADR-0047).
     *
     * @param held the account whose hold is captured, which must stay itself; or null
     */
    Touched balances(TransactionDraft draft, Identity identity, AccountId held, boolean lock) {
        List<UUID> accountIds = new ArrayList<>(new TreeSet<>(
                draft.entries().stream().map(e -> e.account().value()).toList()));
        Map<AccountId, AccountBalance> balances = new HashMap<>();
        Map<AccountId, AccountId> parts = new HashMap<>();
        boolean first = identity.part() == 0;
        JdbcClient.StatementSpec sql = jdbc.sql(
                        (first ? SELECT_BALANCES : SELECT_BALANCES_OF_PARTS) + (lock ? LOCKED : ""))
                .param("tenant", draft.tenantId().value())
                .param("ids", accountIds);
        if (!first) {
            sql = sql.param("part", identity.part()).param("held", held == null ? null : held.value());
        }
        sql.query(rs -> {
            AccountBalance balance = BalanceRows.map(rs, 0);
            balances.put(balance.accountId(), balance);
            // A posting may also name a part itself. Only the one we drew stands in for the whole account.
            if (!first && rs.getInt("part") == identity.part()) {
                parts.put(new AccountId(rs.getObject("part_of", UUID.class)), balance.accountId());
            }
        });
        parts.remove(held);
        return new Touched(draft.onParts(parts), balances);
    }

    /**
     * What a posting works on.
     *
     * @param draft names the accounts whose balances were read
     */
    record Touched(TransactionDraft draft, Map<AccountId, AccountBalance> balances) {}

    /** Inserts the transaction row and its entries. */
    PostedTransaction insert(TransactionDraft draft, PostingPlan plan, Identity identity) {
        Timestamp recordedAt = Timestamp.from(identity.recordedAt());
        template.update(
                "INSERT INTO ledger_transaction (id, tenant_id, type, reference, recorded_at) VALUES (?, ?, ?, ?, ?)",
                identity.transactionId().value(),
                draft.tenantId().value(),
                draft.type().name(),
                draft.reference(),
                recordedAt);
        List<Object[]> rows = new ArrayList<>();
        List<PostedEntry> posted = new ArrayList<>();
        for (int i = 0; i < plan.entries().size(); i++) {
            PostingPlan.PlannedEntry planned = plan.entries().get(i);
            EntryDraft entry = planned.draft();
            EntryId entryId = identity.entryIds().get(i);
            Money amount = entry.amount();
            rows.add(new Object[] {
                entryId.value(),
                draft.tenantId().value(),
                identity.transactionId().value(),
                entry.account().value(),
                amount.currency().code(),
                entry.side().name(),
                amount.amount(),
                planned.accountSeq()
            });
            posted.add(new PostedEntry(entryId, entry.account(), entry.side(), amount, planned.accountSeq()));
        }
        template.batchUpdate(
                "INSERT INTO entry (id, tenant_id, transaction_id, account_id, currency, side, amount, account_seq)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                rows);
        return new PostedTransaction(
                identity.transactionId(),
                draft.tenantId(),
                draft.type(),
                draft.reference(),
                identity.recordedAt(),
                posted);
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

    /** @param part the number of the part that takes the entries of an account with parts */
    record Identity(TransactionId transactionId, List<EntryId> entryIds, Instant recordedAt, int part) {}
}
