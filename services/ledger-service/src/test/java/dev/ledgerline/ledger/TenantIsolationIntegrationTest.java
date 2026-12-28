package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.IdempotentRequests;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.StoredResponse;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.tenant.TenantTables;
import dev.ledgerline.testsupport.tenant.WithoutTenant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Stage 7 acceptance for the ledger: tenant A can never read or change tenant B's data, even through
 * a query whose author forgot about tenants altogether (invariant I9, ADR-0028).
 */
@LedgerIntegrationTest
@WithoutTenant
class TenantIsolationIntegrationTest {

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Autowired
    private LedgerService ledger;

    @Autowired
    private HoldService holds;

    @Autowired
    private IdempotentRequests requests;

    @Autowired
    private AuditTrail audit;

    /** Connected as the service, so what these queries find is what a bug in the service would find. */
    @Autowired
    private JdbcTemplate service;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    private TenantTables tables;

    @BeforeEach
    void bothTenantsHaveRowsInEveryTable() {
        tables = new TenantTables(service, owner);
        for (UUID tenant : List.of(a, b)) {
            TenantScope.run(tenant, () -> {
                Books books = new Books(ledger);
                Account shop = books.open(AccountType.MERCHANT, "INR");
                books.fund(shop, 100, ledger::post);
                requests.handle(
                        books.tenant,
                        new IdempotencyKey(UUID.randomUUID().toString()),
                        RequestFingerprint.of("POST /test", new byte[0]),
                        () -> {
                            holds.authorize(books.tenant, shop.id(), Money.of(1, "INR"), null, null);
                            audit.changed("a hold");
                            return new StoredResponse(201, null, "{}");
                        },
                        refusal -> new StoredResponse(422, null, "{}"));
            });
        }
    }

    @Test
    void aQueryThatForgetsTheTenantStillFindsOnlyItsOwnRows() {
        tables.assertReadsStayInside(a, b);
    }

    @Test
    void aStatementAimedAtAnotherTenantsRowsChangesNothing() {
        tables.assertWritesStayInside(a, b);
    }

    @Test
    void everyTableIsProtected() {
        tables.assertAllProtected();
    }

    @Test
    void anotherTenantsAccountDoesNotExistForMe() {
        Account theirs = TenantScope.call(b, () -> new Books(ledger).open(AccountType.MERCHANT, "INR"));

        assertThat(TenantScope.call(
                        a,
                        () -> service.queryForList(
                                "SELECT id FROM account WHERE id = ?",
                                theirs.id().value())))
                .isEmpty();
        assertThatThrownBy(() -> TenantScope.run(
                        a,
                        () -> service.update(
                                "INSERT INTO account (id, tenant_id, type, currency, created_at)"
                                        + " VALUES (gen_random_uuid(), ?, 'MERCHANT', 'INR', now())",
                                b)))
                .hasStackTraceContaining("row-level security");
    }
}
