package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.LedgerEvents;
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

    private static final String LOCKED = " FOR UPDATE OF b";

    /**
     * Reads one part in place of an account that has several: the draw's remainder is its number. Number
     * 0 is the account itself, so without parts, or while a hold on it is captured, it stays itself.
     *
     * <p>A subquery and not a join: Postgres would rather read the parts of all accounts for a join.
     */
    private static final String SELECT_BALANCES = """
            SELECT b.account_id, b.tenant_id, a.type, b.currency, b.raw_balance, b.held, b.version,
                   a.part_of, a.part = :draw % whole.parts AS drawn
            FROM account_balance b
            JOIN account a ON a.id = b.account_id
            LEFT JOIN account whole ON whole.id = a.part_of
            WHERE b.tenant_id = :tenant
              AND b.account_id = ANY (ARRAY(
                    SELECT CASE WHEN named.parts = 1 OR named.id = :held::uuid THEN named.id
                                ELSE coalesce((SELECT p.id FROM account p
                                               WHERE p.part_of = named.id AND p.part = :draw % named.parts), named.id)
                           END
                    FROM account named
                    WHERE named.id IN (:ids)))
            ORDER BY b.account_id
            """;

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

    /** Ids, timestamp and draw for one posting, made once so a retried attempt writes the same values. */
    Identity newIdentity(TransactionDraft draft) {
        List<EntryId> entryIds = new ArrayList<>();
        for (int i = 0; i < draft.entries().size(); i++) {
            entryIds.add(new EntryId(ids.next()));
        }
        int draw = ThreadLocalRandom.current().nextInt(Integer.MAX_VALUE);
        return new Identity(new TransactionId(ids.next()), entryIds, Instant.now(clock), draw);
    }

    /**
     * Reads the balances a draft touches, in account-id order. With {@code lock}, each row is
     * locked as it is read; because the order is always the same, two postings can't deadlock.
     *
     * <p>An account that has parts is replaced by the one this posting drew (ADR-0047, ADR-0048).
     *
     * @param held the account whose hold is captured, which must stay itself; or null
     */
    Touched balances(TransactionDraft draft, Identity identity, AccountId held, boolean lock) {
        List<UUID> accountIds = new ArrayList<>(new TreeSet<>(
                draft.entries().stream().map(e -> e.account().value()).toList()));
        Map<AccountId, AccountBalance> balances = new HashMap<>();
        Map<AccountId, AccountId> drawn = new HashMap<>();
        Map<AccountId, LedgerEvents.EntryAccount> accounts = new HashMap<>();
        jdbc.sql(SELECT_BALANCES + (lock ? LOCKED : ""))
                .param("tenant", draft.tenantId().value())
                .param("ids", accountIds)
                .param("draw", identity.draw())
                .param("held", held == null ? null : held.value())
                .query(rs -> {
                    AccountBalance balance = BalanceRows.map(rs, 0);
                    balances.put(balance.accountId(), balance);
                    UUID partOf = rs.getObject("part_of", UUID.class);
                    AccountId whole = partOf == null ? null : new AccountId(partOf);
                    accounts.put(balance.accountId(), new LedgerEvents.EntryAccount(balance.type(), whole));
                    // A posting may also name a part itself. Only the one we drew stands in for the whole account.
                    if (rs.getBoolean("drawn")) {
                        drawn.put(whole, balance.accountId());
                    }
                });
        drawn.remove(held);
        return new Touched(draft.onParts(drawn), balances, accounts);
    }

    /**
     * What a posting works on.
     *
     * @param draft names the accounts whose balances were read
     * @param accounts what events say about these accounts
     */
    record Touched(
            TransactionDraft draft,
            Map<AccountId, AccountBalance> balances,
            Map<AccountId, LedgerEvents.EntryAccount> accounts) {}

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

    /** @param draw a random number that picks the part of each account with parts; 0 picks the account itself */
    record Identity(TransactionId transactionId, List<EntryId> entryIds, Instant recordedAt, int draw) {

        Identity onNamedAccounts() {
            return new Identity(transactionId, entryIds, recordedAt, 0);
        }
    }
}
