package dev.ledgerline.tenancy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.tenancy.config.TenancyConfiguration;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Every query here forgets its {@code WHERE tenant_id}. The database has to make up for it. */
@RequiresDocker
@SpringBootTest(properties = "spring.datasource.hikari.maximum-pool-size=1")
class TenantIsolationIntegrationTest {

    private static final UUID A = new UUID(0, 0xA);
    private static final UUID B = new UUID(0, 0xB);

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({TenancyConfiguration.class, PostgresWithAppRoleConfiguration.class})
    static class App {

        @Bean
        InitializingBean tables(@DatabaseOwner JdbcTemplate owner) {
            return () -> new ResourceDatabasePopulator(new ClassPathResource("tenancy-tables.sql"))
                    .execute(owner.getDataSource());
        }
    }

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactionManager;

    @Autowired
    EveryTenant everyTenant;

    @Autowired
    @DatabaseOwner
    JdbcTemplate owner;

    @BeforeEach
    void oneNoteEach() {
        owner.execute("TRUNCATE note");
        owner.update("INSERT INTO note (tenant_id, body) VALUES (?, 'from A'), (?, 'from B')", A, B);
    }

    @Test
    void aQueryWithoutAWhereClauseOnlyFindsTheTenantsOwnRows() {
        assertThat(notes(A)).containsExactly("from A");
        assertThat(notes(B)).containsExactly("from B");
    }

    @Test
    void aPooledConnectionDoesNotRememberItsLastTenant() {
        // The pool has one connection, so all of these use the same one.
        assertThat(notes(A)).containsExactly("from A");
        assertThatThrownBy(this::notes).hasMessageContaining("no tenant in scope");
        assertThat(notes(B)).containsExactly("from B");
    }

    @Test
    void withoutATenantEveryQueryFailsInsteadOfFindingNothing() {
        assertThatThrownBy(this::notes)
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("no tenant in scope");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO note (body) VALUES ('whose?')"))
                .hasMessageContaining("no tenant in scope");
    }

    @Test
    void aTransactionThatStartedOutsideTheScopeHasNoTenant() {
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> transactions.execute(status -> notes(A))).hasMessageContaining("no tenant in scope");
        List<String> inside = TenantScope.call(A, () -> transactions.execute(status -> notes()));
        assertThat(inside).containsExactly("from A");
    }

    @Test
    void writesCannotReachAnotherTenantEither() {
        int updated = TenantScope.call(A, () -> jdbc.update("UPDATE note SET body = 'changed by A'"));
        int deleted = TenantScope.call(A, () -> jdbc.update("DELETE FROM note WHERE tenant_id = ?", B));

        assertThat(updated).isEqualTo(1);
        assertThat(deleted).isZero();
        assertThat(notes(B)).containsExactly("from B");
        assertThatThrownBy(() -> TenantScope.run(
                        A, () -> jdbc.update("INSERT INTO note (tenant_id, body) VALUES (?, 'planted')", B)))
                .rootCause()
                .hasMessageContaining("row-level security");
        assertThatThrownBy(() -> TenantScope.run(A, () -> jdbc.update("UPDATE note SET tenant_id = ?", B)))
                .rootCause()
                .hasMessageContaining("row-level security");
    }

    @Test
    void aRowWithoutATenantGetsTheOneInScope() {
        TenantScope.run(A, () -> jdbc.update("INSERT INTO note (body) VALUES ('mine')"));

        assertThat(notes(A)).containsExactlyInAnyOrder("from A", "mine");
        assertThat(notes(B)).containsExactly("from B");
    }

    @Test
    void theJobsRoleSeesEveryTenantButOnlyWithTheRightsItWasGiven() {
        List<String> all = everyTenant
                .jdbc()
                .sql("SELECT body FROM note ORDER BY id")
                .query(String.class)
                .list();

        assertThat(all).containsExactly("from A", "from B");
        assertThatThrownBy(() -> everyTenant.jdbc().sql("DELETE FROM note").update())
                .rootCause()
                .hasMessageContaining("permission denied");
    }

    @Test
    void theCheckAcceptsThisSetup() {
        assertThatCode(() -> check(dataSource).afterSingletonsInstantiated()).doesNotThrowAnyException();
    }

    @Test
    void theCheckRefusesARoleThatRowSecurityDoesNotApplyTo() {
        assertThatThrownBy(() -> check(owner.getDataSource()).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("[note]")
                .hasMessageContaining("superuser");
    }

    @Test
    void theCheckRefusesATableWithoutRowSecurity() {
        owner.execute("CREATE TABLE forgotten (tenant_id uuid NOT NULL)");
        try {
            assertThatThrownBy(() -> check(dataSource).afterSingletonsInstantiated())
                    .hasMessageContaining("[forgotten]");
        } finally {
            owner.execute("DROP TABLE forgotten");
        }
    }

    @Test
    void theCheckRefusesTheJobsRoleAsTheServicesOwn() {
        assertThatThrownBy(() -> check(everyTenant.dataSource()).afterSingletonsInstantiated())
                .hasMessageContaining("note.every_tenant");
    }

    @Test
    void theCheckRefusesAServiceRoleThatIsAMemberOfTheJobsRole() {
        owner.execute("GRANT jobs_user TO app_user");
        try {
            assertThatThrownBy(() -> check(dataSource).afterSingletonsInstantiated())
                    .hasMessageContaining("note.every_tenant");
        } finally {
            owner.execute("REVOKE jobs_user FROM app_user");
        }
    }

    private TenantIsolationCheck check(DataSource service) {
        return new TenantIsolationCheck(service, everyTenant);
    }

    private List<String> notes(UUID tenant) {
        return TenantScope.call(tenant, this::notes);
    }

    private List<String> notes() {
        return jdbc.queryForList("SELECT body FROM note", String.class);
    }
}
