package dev.ledgerline.notification.adapter.out.persistence;

import dev.ledgerline.notification.application.EndpointStore;
import dev.ledgerline.notification.domain.WebhookEndpoint;
import dev.ledgerline.notification.domain.WebhookEndpoint.State;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcEndpointStore implements EndpointStore {

    private static final String IN_USE =
            "SELECT * FROM webhook_endpoint WHERE tenant_id = :tenant AND state <> 'REMOVED'";

    private final JdbcClient jdbc;

    JdbcEndpointStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void lockAccount(UUID tenant, UUID account) {
        // There is no row to lock: accounts live in the ledger. Two accounts with the same hash only
        // wait for each other for a moment.
        var _ = jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))::text")
                .param("key", "webhook_endpoint " + tenant + " " + account)
                .query(String.class)
                .single();
    }

    @Override
    public boolean insert(WebhookEndpoint endpoint) {
        return jdbc.sql("""
                        INSERT INTO webhook_endpoint
                            (id, tenant_id, account_id, url, state, state_since, secret_version, secret_since, created_at)
                        VALUES (:id, :tenant, :account, :url, :state, :stateSince, :version, :secretSince, :createdAt)
                        ON CONFLICT (tenant_id, account_id, url) WHERE state <> 'REMOVED' DO NOTHING
                        """)
                        .param("id", endpoint.id())
                        .param("tenant", endpoint.tenant())
                        .param("account", endpoint.account())
                        .param("url", endpoint.url().toString())
                        .param("state", endpoint.state().name())
                        .param("stateSince", Timestamp.from(endpoint.stateSince()))
                        .param("version", endpoint.secretVersion())
                        .param("secretSince", Timestamp.from(endpoint.secretSince()))
                        .param("createdAt", Timestamp.from(endpoint.createdAt()))
                        .update()
                == 1;
    }

    @Override
    public Optional<WebhookEndpoint> find(UUID tenant, UUID id) {
        return one(IN_USE + " AND id = :id", tenant, id);
    }

    @Override
    public Optional<WebhookEndpoint> lock(UUID tenant, UUID id) {
        return one(IN_USE + " AND id = :id FOR UPDATE", tenant, id);
    }

    @Override
    public List<WebhookEndpoint> of(UUID tenant, UUID account) {
        return jdbc.sql(IN_USE + " AND account_id = :account ORDER BY id")
                .param("tenant", tenant)
                .param("account", account)
                .query((rs, _) -> endpoint(rs, ""))
                .list();
    }

    @Override
    public void save(WebhookEndpoint endpoint) {
        jdbc.sql("""
                        UPDATE webhook_endpoint
                        SET state = :state, state_since = :stateSince,
                            secret_version = :version, secret_since = :secretSince
                        WHERE tenant_id = :tenant AND id = :id
                        """)
                .param("state", endpoint.state().name())
                .param("stateSince", Timestamp.from(endpoint.stateSince()))
                .param("version", endpoint.secretVersion())
                .param("secretSince", Timestamp.from(endpoint.secretSince()))
                .param("tenant", endpoint.tenant())
                .param("id", endpoint.id())
                .update();
    }

    private Optional<WebhookEndpoint> one(String sql, UUID tenant, UUID id) {
        return jdbc.sql(sql)
                .param("tenant", tenant)
                .param("id", id)
                .query((rs, _) -> endpoint(rs, ""))
                .optional();
    }

    /**
     * Reads an endpoint from a row.
     *
     * @param prefix of its columns' names, to tell them from others in a join
     */
    static WebhookEndpoint endpoint(ResultSet rs, String prefix) throws SQLException {
        return new WebhookEndpoint(
                rs.getObject(prefix + "id", UUID.class),
                rs.getObject(prefix + "tenant_id", UUID.class),
                rs.getObject(prefix + "account_id", UUID.class),
                URI.create(rs.getString(prefix + "url")),
                State.valueOf(rs.getString(prefix + "state")),
                rs.getTimestamp(prefix + "state_since").toInstant(),
                rs.getInt(prefix + "secret_version"),
                rs.getTimestamp(prefix + "secret_since").toInstant(),
                rs.getTimestamp(prefix + "created_at").toInstant());
    }
}
