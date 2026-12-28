package dev.ledgerline.tenancy;

import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Refuses to start a service whose tenants aren't kept apart. Row-level security is easy to switch
 * off by accident: Postgres skips it for superusers and for a table's owner, so one wrong user name
 * in the configuration would disable it without a single error.
 *
 * <p>Runs once all beans exist, so after the migrations and before the first request, event or job.
 */
public final class TenantIsolationCheck implements SmartInitializingSingleton {

    /** The policy that limits the service's role to the tenant in scope, in every migration. */
    static final String OWN_TENANT_POLICY = "own_tenant";

    private final DataSource service;
    private final EveryTenant everyTenant;

    public TenantIsolationCheck(DataSource service, EveryTenant everyTenant) {
        this.service = service;
        this.everyTenant = everyTenant;
    }

    @Override
    public void afterSingletonsInstantiated() {
        JdbcClient jdbc = JdbcClient.create(service);
        refuseUnprotectedTables(jdbc);
        refuseUnprotectedTables(everyTenant.jdbc());
        refuseWiderPolicies(jdbc);
    }

    private static void refuseUnprotectedTables(JdbcClient jdbc) {
        List<String> unprotected = jdbc.sql("""
                        SELECT c.relname FROM pg_class c
                        WHERE c.relnamespace = current_schema()::regnamespace
                          AND c.relkind IN ('r', 'p')
                          AND EXISTS (SELECT 1 FROM pg_attribute a
                                      WHERE a.attrelid = c.oid AND a.attname = 'tenant_id' AND NOT a.attisdropped)
                          AND NOT row_security_active(c.oid)
                        ORDER BY c.relname
                        """).query(String.class).list();
        if (!unprotected.isEmpty()) {
            throw new IllegalStateException("row-level security doesn't apply to database role '" + role(jdbc) + "' on "
                    + unprotected + ". Is it a superuser or the tables' owner?");
        }
    }

    /** The service's own role must not also be the one that sees every tenant, or a member of it. */
    private static void refuseWiderPolicies(JdbcClient jdbc) {
        List<String> wider = jdbc.sql("""
                        SELECT DISTINCT p.tablename || '.' || p.policyname
                        FROM pg_policies p CROSS JOIN unnest(p.roles) AS granted(role)
                        WHERE p.schemaname = current_schema()
                          AND p.permissive = 'PERMISSIVE'
                          AND p.policyname <> :own
                          AND CASE granted.role WHEN 'public' THEN true
                                   ELSE pg_has_role(current_user, granted.role, 'MEMBER') END
                        ORDER BY 1
                        """)
                .param("own", OWN_TENANT_POLICY)
                .query(String.class)
                .list();
        if (!wider.isEmpty()) {
            throw new IllegalStateException(
                    "database role '" + role(jdbc) + "' can reach other tenants through policies " + wider);
        }
    }

    private static String role(JdbcClient jdbc) {
        return jdbc.sql("SELECT current_user::text").query(String.class).single();
    }
}
