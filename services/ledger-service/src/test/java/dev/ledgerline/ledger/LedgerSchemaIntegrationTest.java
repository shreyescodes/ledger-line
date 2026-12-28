package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.HoldId;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.tenancy.EveryTenant;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The database enforces the ledger's invariants on its own (ADR-0013), so even a buggy or
 * malicious caller with the service's credentials can't break them, and the owner can't quietly
 * edit history either.
 */
@LedgerIntegrationTest
class LedgerSchemaIntegrationTest {

    @Autowired
    private LedgerService ledger;

    @Autowired
    private HoldService holds;

    /** Connected as the service's least-privilege role. */
    @Autowired
    private JdbcTemplate app;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @Autowired
    private EveryTenant everyTenant;

    private Books books;
    private Account alice;
    private Account bob;

    @BeforeEach
    void setUp() {
        books = new Books(ledger);
        alice = books.open(AccountType.CUSTOMER_WALLET, "INR");
        bob = books.open(AccountType.CUSTOMER_WALLET, "INR");
        books.fund(alice, 10_000);
    }

    @Test
    void anUnbalancedTransactionIsRefusedAtCommit() {
        assertThatThrownBy(() -> inOneTransaction(() -> {
                    UUID tx = insertTransaction();
                    insertEntry(tx, alice, "DEBIT", 100, "INR", 1001);
                    insertEntry(tx, bob, "CREDIT", 99, "INR", 1001);
                }))
                .hasStackTraceContaining("does not balance");
    }

    @Test
    void aTransactionNeedsAtLeastTwoEntries() {
        assertThatThrownBy(() -> inOneTransaction(() -> {
                    UUID tx = insertTransaction();
                    insertEntry(tx, alice, "DEBIT", 100, "INR", 1001);
                }))
                .hasStackTraceContaining("at least 2 are required");
    }

    @Test
    void theAppRoleCanOnlyAddToTheAuditLog() {
        for (String sql :
                List.of("SELECT * FROM audit_log", "UPDATE audit_log SET actor = 'x'", "DELETE FROM audit_log")) {
            assertThatThrownBy(() -> app.execute(sql)).as(sql).hasStackTraceContaining("permission denied");
        }
    }

    @Test
    void theAppRoleCanNotUpdateOrDeleteEntries() {
        PostedTransaction posted = ledger.post(books.transfer(alice, bob, 500));
        UUID entry = posted.entries().get(0).id().value();

        assertThatThrownBy(() -> app.update("UPDATE entry SET amount = 1 WHERE id = ?", entry))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> app.update("DELETE FROM entry WHERE id = ?", entry))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> app.update(
                        "DELETE FROM ledger_transaction WHERE id = ?",
                        posted.id().value()))
                .hasStackTraceContaining("permission denied");
    }

    @Test
    void evenTheOwnerCanNotRewriteHistory() {
        PostedTransaction posted = ledger.post(books.transfer(alice, bob, 500));
        UUID entry = posted.entries().get(0).id().value();

        assertThatThrownBy(() -> owner.update("UPDATE entry SET amount = 1 WHERE id = ?", entry))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> owner.update("DELETE FROM entry WHERE id = ?", entry))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(() -> owner.execute("TRUNCATE entry")).hasStackTraceContaining("append-only");
    }

    @Test
    void anEntryMustBeInItsAccountsCurrency() {
        assertThatThrownBy(() -> inOneTransaction(() -> {
                    UUID tx = insertTransaction();
                    insertEntry(tx, alice, "DEBIT", 100, "USD", 1001);
                    insertEntry(tx, bob, "CREDIT", 100, "USD", 1001);
                }))
                .hasStackTraceContaining("foreign key");
    }

    @Test
    void theDatabaseItselfRefusesAnOverdraft() {
        // A wallet is credit-normal: a positive raw (debit) balance would mean Acme is owed money.
        assertThatThrownBy(() -> app.update(
                        "UPDATE account_balance SET raw_balance = 1 WHERE account_id = ?",
                        alice.id().value()))
                .hasStackTraceContaining("balance_not_overdrawn");
    }

    @Test
    void theAppRoleCanNotChangeAnAccountsFlags() {
        assertThatThrownBy(() -> app.update(
                        "UPDATE account_balance SET non_negative = false WHERE account_id = ?",
                        alice.id().value()))
                .hasStackTraceContaining("permission denied");
    }

    @Test
    void theDatabaseItselfKeepsHeldMoneyFromBeingSpent() {
        holds.authorize(books.tenant, alice.id(), Money.of(9_000, "INR"), null, null);

        // Alice has 10,000, of which 1,000 is available. A buggy posting tries to leave her 8,999.
        assertThatThrownBy(() -> app.update(
                        "UPDATE account_balance SET raw_balance = -8999 WHERE account_id = ?",
                        alice.id().value()))
                .hasStackTraceContaining("balance_not_overdrawn");
    }

    @Test
    void theDatabaseItselfResolvesAHoldOnlyOnce() {
        UUID hold = holds.authorize(books.tenant, alice.id(), Money.of(500, "INR"), null, null)
                .id()
                .value();

        assertThatThrownBy(() -> app.update("UPDATE hold SET amount = 1 WHERE id = ?", hold))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> app.update("DELETE FROM hold WHERE id = ?", hold))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> owner.update("UPDATE hold SET amount = 1 WHERE id = ?", hold))
                .hasStackTraceContaining("can only be resolved, not edited");
        assertThatThrownBy(() -> owner.update("DELETE FROM hold WHERE id = ?", hold))
                .hasStackTraceContaining("append-only");
        assertThatThrownBy(
                        () -> app.update("UPDATE hold SET status = 'EXPIRED', resolved_at = now() WHERE id = ?", hold))
                .as("a hold without an expiry can't expire (I15)")
                .hasStackTraceContaining("hold_expires_only_if_it_can");

        holds.voidHold(books.tenant, new HoldId(hold));

        assertThatThrownBy(() -> app.update("UPDATE hold SET status = 'ACTIVE', resolved_at = NULL WHERE id = ?", hold))
                .hasStackTraceContaining("is already VOIDED");
    }

    @Test
    void anEventCanNotBeChangedOrLostBeforeItIsPublished() {
        ledger.post(books.transfer(alice, bob, 500));
        UUID tenant = books.tenant.value();

        for (String change : List.of(
                "UPDATE outbox SET payload = '{}'", "UPDATE outbox SET published_at = now()", "DELETE FROM outbox")) {
            assertThatThrownBy(() -> app.update(change))
                    .as("a request only adds events: %s", change)
                    .hasStackTraceContaining("permission denied");
        }
        assertThatThrownBy(() -> jobs("UPDATE outbox SET payload = '{}' WHERE tenant_id = ?", tenant))
                .hasStackTraceContaining("permission denied");
        assertThatThrownBy(() -> jobs("DELETE FROM outbox WHERE tenant_id = ?", tenant))
                .hasStackTraceContaining("has not been published yet");
        assertThatThrownBy(() -> owner.execute("TRUNCATE outbox")).hasStackTraceContaining("append-only");

        jobs("UPDATE outbox SET published_at = now() WHERE tenant_id = ?", tenant);
        assertThat(jobs("DELETE FROM outbox WHERE tenant_id = ?", tenant)).isPositive();
    }

    /** It sees everyone's books, so it must not be able to change them. */
    @Test
    void theJobsRoleCanNotTouchTheBooks() {
        for (String change : List.of(
                "UPDATE account_balance SET raw_balance = 0",
                "UPDATE hold SET status = 'VOIDED'",
                "DELETE FROM entry",
                "INSERT INTO ledger_transaction DEFAULT VALUES",
                "UPDATE idempotency_key SET response_body = 'mine'")) {
            assertThatThrownBy(() -> jobs(change)).as(change).hasStackTraceContaining("permission denied");
        }
    }

    @Test
    void theAppRoleCanStillPostThroughTheLedger() {
        PostedTransaction posted = ledger.post(books.transfer(alice, bob, 500));

        assertThat(posted.entries()).hasSize(2);
        assertThat(ledger.account(books.tenant, bob.id()).balance().ledger().amount())
                .isEqualTo(500);
    }

    private int jobs(String sql, Object... params) {
        return everyTenant.jdbc().sql(sql).params(params).update();
    }

    private void inOneTransaction(Runnable work) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> work.run());
    }

    private UUID insertTransaction() {
        UUID id = UUID.randomUUID();
        app.update(
                "INSERT INTO ledger_transaction (id, tenant_id, type, recorded_at) VALUES (?, ?, 'ADJUSTMENT', ?)",
                id,
                books.tenant.value(),
                Timestamp.from(Instant.parse("2026-11-02T10:00:00Z")));
        return id;
    }

    private void insertEntry(UUID tx, Account account, String side, long amount, String currency, long seq) {
        app.update(
                "INSERT INTO entry (id, tenant_id, transaction_id, account_id, currency, side, amount, account_seq)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(),
                books.tenant.value(),
                tx,
                account.id().value(),
                currency,
                side,
                amount,
                seq);
    }
}
