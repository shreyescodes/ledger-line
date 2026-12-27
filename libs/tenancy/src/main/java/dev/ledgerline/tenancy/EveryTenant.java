package dev.ledgerline.tenancy;

import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Database access across all tenants, for the few jobs that need it: finding work that is due,
 * publishing the outbox, deleting old rows, checking the books (ADR-0029).
 *
 * <p>It connects as a role of its own. That role sees every tenant's rows but can change almost
 * nothing, and code that serves requests never has it. Each service's {@code ArchitectureTest} lists
 * the classes that may use this type, so another one can't slip in unnoticed.
 */
public final class EveryTenant {

    private final DataSource dataSource;
    private final JdbcClient jdbc;
    private final PlatformTransactionManager transactionManager;

    public EveryTenant(DataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbc = JdbcClient.create(dataSource);
        this.transactionManager = new JdbcTransactionManager(dataSource);
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    /** For transactions on this role's connections. They are separate from the service's own. */
    public PlatformTransactionManager transactionManager() {
        return transactionManager;
    }

    DataSource dataSource() {
        return dataSource;
    }
}
