package dev.ledgerline.tenancy;

import dev.ledgerline.common.tenant.TenantScope;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Tells Postgres which tenant a connection works for, each time one is borrowed. The row-level
 * security policies compare every row with that setting (the {@code current_tenant()} function in
 * the migrations), so a query that forgets its {@code WHERE tenant_id = ...} still can't reach
 * another tenant.
 *
 * <p>The setting is written on every borrow, also when no tenant is in scope. So what the previous
 * user of a pooled connection left behind never counts.
 */
public final class TenantDataSource extends DelegatingDataSource {

    /** Not a UUID on purpose: a query without a tenant fails and says why, instead of finding nothing. */
    static final String NO_TENANT = "no tenant in scope";

    public TenantDataSource(DataSource target) {
        super(target);
    }

    @Override
    public Connection getConnection() throws SQLException {
        return forCurrentTenant(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return forCurrentTenant(super.getConnection(username, password));
    }

    private static Connection forCurrentTenant(Connection connection) throws SQLException {
        // Session-level, not SET LOCAL: no transaction has started yet, and statements outside a
        // transaction need the tenant too.
        try (PreparedStatement statement =
                connection.prepareStatement("SELECT set_config('app.tenant_id', ?, false)")) {
            statement.setString(1, TenantScope.current().map(UUID::toString).orElse(NO_TENANT));
            statement.execute();
            return connection;
        } catch (SQLException | RuntimeException e) {
            try {
                connection.close();
            } catch (SQLException closing) {
                e.addSuppressed(closing);
            }
            throw e;
        }
    }
}
