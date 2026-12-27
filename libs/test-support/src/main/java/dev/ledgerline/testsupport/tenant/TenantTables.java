package dev.ledgerline.testsupport.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Checks a service's whole schema for tenant isolation (invariant I9, ADR-0028). It asks the
 * database which tables there are, so a table that a later migration adds is checked as well, and
 * fails until it is protected and has test data.
 */
public final class TenantTables {

    private static final String APP = PostgresWithAppRoleConfiguration.APP_ROLE;
    private static final String JOBS = PostgresWithAppRoleConfiguration.JOBS_ROLE;

    private final JdbcTemplate service;
    private final JdbcTemplate owner;
    private final List<String> tables;

    /**
     * Finds the tables to check.
     *
     * @param service the service's own connection, under row-level security
     * @param owner sees everything; used to know what is really there
     * @param withoutTenants tables that hold no tenant's data, so every one of them needs a good reason
     */
    public TenantTables(JdbcTemplate service, JdbcTemplate owner, String... withoutTenants) {
        this.service = service;
        this.owner = owner;
        this.tables = new ArrayList<>(owner.queryForList("""
                SELECT relname FROM pg_class
                WHERE relnamespace = 'public'::regnamespace AND relkind IN ('r', 'p')
                  AND relname <> 'flyway_schema_history'
                ORDER BY relname
                """, String.class));
        assertThat(tables).as("exceptions that exist").containsAll(List.of(withoutTenants));
        tables.removeAll(List.of(withoutTenants));
        assertThat(tables).isNotEmpty();
    }

    /** Every table says whose its rows are, and has exactly the two policies. */
    public void assertAllProtected() {
        for (String table : tables) {
            assertThat(owner.queryForList("""
                            SELECT format('%s to %s: %s, %s', policyname, array_to_string(roles, ','), qual,
                                          coalesce(with_check, 'same'))
                            FROM pg_policies WHERE tablename = ? ORDER BY policyname
                            """, String.class, table))
                    .as("policies on %s", table)
                    .containsExactly(
                            "every_tenant to " + JOBS + ": true, same",
                            "own_tenant to " + APP
                                    + ": (tenant_id = current_tenant()), (tenant_id = current_tenant())");
            assertThat(owner.queryForObject(
                            "SELECT relrowsecurity FROM pg_class WHERE oid = ?::regclass", Boolean.class, table))
                    .as("row-level security on %s", table)
                    .isTrue();
        }
    }

    /** Reads every table as {@code reader}, with no WHERE clause at all. */
    public void assertReadsStayInside(UUID reader, UUID other) {
        for (String table : tables) {
            long own = rowsOf(reader, table);
            assertThat(own).as("test data: rows of the reader in %s", table).isPositive();
            assertThat(rowsOf(other, table))
                    .as("test data: rows of the other tenant in %s", table)
                    .isPositive();
            String everything = "SELECT tenant_id FROM " + table;
            if (!may("SELECT", table)) {
                assertThatThrownBy(() -> as(reader, () -> service.queryForList(everything, UUID.class)))
                        .as("reading %s", table)
                        .hasStackTraceContaining("permission denied");
                continue;
            }
            assertThat(as(reader, () -> service.queryForList(everything, UUID.class)))
                    .as("what a query without WHERE finds in %s", table)
                    .hasSize(Math.toIntExact(own))
                    .containsOnly(reader);
        }
    }

    /** Aims an insert, update and delete at {@code other}'s rows in every table, as {@code writer}. */
    public void assertWritesStayInside(UUID writer, UUID other) {
        for (String table : tables) {
            assertThat(rowsOf(other, table))
                    .as("test data: rows of the other tenant in %s", table)
                    .isPositive();
            if (may("INSERT", table)) {
                assertThatThrownBy(() -> as(
                                writer,
                                () -> service.update("INSERT INTO " + table + " (tenant_id) VALUES (?)", other)))
                        .as("inserting into %s for another tenant", table)
                        .hasStackTraceContaining("violates row-level security policy");
            }
            if (!may("SELECT", table)) {
                continue; // then no UPDATE or DELETE can even look for a row
            }
            for (String column : updatable(table)) {
                assertThat(as(
                                writer,
                                () -> service.update(
                                        "UPDATE %1$s SET %2$s = %2$s WHERE tenant_id = ?".formatted(table, column),
                                        other)))
                        .as("another tenant's rows that an update of %s.%s reaches", table, column)
                        .isZero();
            }
            if (may("DELETE", table)) {
                assertThat(as(writer, () -> service.update("DELETE FROM " + table + " WHERE tenant_id = ?", other)))
                        .as("another tenant's rows that a delete from %s reaches", table)
                        .isZero();
            }
        }
    }

    private long rowsOf(UUID tenant, String table) {
        Long rows = owner.queryForObject("SELECT count(*) FROM " + table + " WHERE tenant_id = ?", Long.class, tenant);
        return rows == null ? 0 : rows;
    }

    private boolean may(String privilege, String table) {
        return Boolean.TRUE.equals(
                owner.queryForObject("SELECT has_table_privilege(?, ?, ?)", Boolean.class, APP, table, privilege));
    }

    private List<String> updatable(String table) {
        return owner.queryForList("""
                SELECT attname FROM pg_attribute
                WHERE attrelid = ?::regclass AND attnum > 0 AND NOT attisdropped
                  AND has_column_privilege(?, attrelid, attnum, 'UPDATE')
                """, String.class, table, APP);
    }

    private static <T> T as(UUID tenant, ScopedValue.CallableOp<T, RuntimeException> work) {
        return TenantScope.call(tenant, work);
    }
}
