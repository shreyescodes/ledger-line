package dev.ledgerline.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.reconciliation.application.BreakStore.Filter;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.tenancy.EveryTenant;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.tenant.TenantTables;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Stage 7 acceptance for reconciliation: tenant A can never read or change tenant B's data, even
 * through a query whose author forgot about tenants altogether (invariant I9, ADR-0028). That
 * includes the tables of Spring Batch, whose queries we don't write.
 */
@ReconciliationIntegrationTest
class TenantIsolationIntegrationTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePayments payments;

    @Autowired
    private FakePsp psp;

    @Autowired
    private ReconciliationService reconciliation;

    @Autowired
    private InScope.Breaks breaks;

    /** Connected as the service, so what these queries find is what a bug in the service would find. */
    @Autowired
    private JdbcTemplate service;

    @Autowired
    private EveryTenant everyTenant;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    private UUID a;
    private UUID b;
    private TenantTables tables;

    @BeforeEach
    void bothTenantsHaveRowsInEveryTable() {
        a = dayWithABreak();
        b = dayWithABreak();
        tables = new TenantTables(service, owner);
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

    /** Foreign keys are checked with the owner's rights, so they see everybody's rows. */
    @Test
    void anotherTenantsBreakCanNotBePointedAt() {
        UUID theirs = owner.queryForObject("SELECT id FROM settlement_break WHERE tenant_id = ?", UUID.class, b);

        assertThatThrownBy(() -> TenantScope.run(
                        a,
                        () -> service.update(
                                "INSERT INTO break_amount (break_id, currency, amount) VALUES (?, 'USD', 1)", theirs)))
                .rootCause()
                .hasMessageContaining("violates foreign key constraint");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE settlement_line SET amount = amount + 1",
                "UPDATE book_item SET amount = amount + 1",
                "UPDATE break_amount SET amount = amount + 1",
                "UPDATE break_event SET note = 'nothing happened'",
                "DELETE FROM break_event",
                "UPDATE ledger_posting_entry SET amount = amount + 1",
                "UPDATE settlement_total SET closing = 0",
                "DELETE FROM settlement_break",
                "DELETE FROM batch_job_execution",
                "SELECT * FROM audit_log",
                "DELETE FROM audit_log"
            })
    void theServiceItselfMayNot(String sql) {
        assertThatThrownBy(() -> TenantScope.run(a, () -> service.execute(sql)))
                .rootCause()
                .hasMessageContaining("permission denied");
    }

    @Test
    void theJobsMayOnlyLookForWork() {
        assertThatThrownBy(() -> everyTenant
                        .jdbc()
                        .sql("UPDATE ledger_posting SET state = 'POSTED'")
                        .update())
                .rootCause()
                .hasMessageContaining("permission denied");
        for (String table : List.of("settlement_break", "settlement_line", "batch_job_execution")) {
            assertThatThrownBy(() -> everyTenant
                            .jdbc()
                            .sql("SELECT * FROM " + table)
                            .query()
                            .listOfRows())
                    .rootCause()
                    .hasMessageContaining("permission denied");
        }
    }

    private UUID dayWithABreak() {
        Company company = new Company(ledger, payments, psp);
        company.deliver(DAY, company.topUp(DAY, company.alice, 1_000).withAmount(1_100));
        assertThat(reconciliation.reconcile(company.tenant, DAY)).isTrue();
        List<SettlementBreak> found = breaks.list(company.tenant, new Filter(null, null, null, null, 10));
        assertThat(found).hasSize(1);
        breaks.addNote(company.tenant, found.getFirst().id(), "asha", "asked the PSP");
        return company.tenant.value();
    }
}
