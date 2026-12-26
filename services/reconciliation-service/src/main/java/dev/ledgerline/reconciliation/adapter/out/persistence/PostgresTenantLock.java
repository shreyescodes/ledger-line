package dev.ledgerline.reconciliation.adapter.out.persistence;

import dev.ledgerline.reconciliation.application.TenantLock;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.support.SQLErrorCodeSQLExceptionTranslator;
import org.springframework.stereotype.Component;

/**
 * An advisory lock of a Postgres session. It needs a connection of its own for as long as the work
 * takes. If this process dies, Postgres notices the closed connection and frees the lock, which a
 * row that says "running" can't do.
 */
@Component
class PostgresTenantLock implements TenantLock {

    private static final Logger LOG = LoggerFactory.getLogger(PostgresTenantLock.class);

    private final DataSource dataSource;

    PostgresTenantLock(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public boolean whileHeld(TenantId tenant, Runnable work) {
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            if (!ask(connection, "SELECT pg_try_advisory_lock(hashtextextended(?, 0))", tenant)) {
                return false;
            }
            try {
                work.run();
                return true;
            } finally {
                release(connection, tenant);
            }
        } catch (SQLException e) {
            throw new SQLErrorCodeSQLExceptionTranslator(dataSource).translate("tenant lock", null, e);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    private static boolean ask(Connection connection, String sql, TenantId tenant) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, "reconciliation " + tenant);
            try (ResultSet answer = statement.executeQuery()) {
                return answer.next() && answer.getBoolean(1);
            }
        }
    }

    /** The connection goes back to the pool, so it must not take the lock along. */
    private static void release(Connection connection, TenantId tenant) {
        try {
            if (ask(connection, "SELECT pg_advisory_unlock(hashtextextended(?, 0))", tenant)) {
                return;
            }
            LOG.warn("The lock of tenant {} was lost while it was in use", tenant);
        } catch (SQLException e) {
            LOG.warn("The lock of tenant {} can't be released, closing its connection", tenant, e);
        }
        try {
            connection.abort(Runnable::run);
        } catch (SQLException e) {
            LOG.warn("The connection with the lock of tenant {} can't be closed", tenant, e);
        }
    }
}
