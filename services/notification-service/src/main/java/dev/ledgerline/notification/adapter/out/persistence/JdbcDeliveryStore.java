package dev.ledgerline.notification.adapter.out.persistence;

import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.notification.application.DeliveryStore;
import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import dev.ledgerline.tenancy.EveryTenant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDeliveryStore implements DeliveryStore {

    /**
     * Asks each endpoint for its first few. A plain {@code ORDER BY next_attempt_at LIMIT n} would
     * hand out only the longest queue, so one receiver that is down would hold up everybody.
     */
    private static final String CLAIM = """
            WITH due AS MATERIALIZED (
                SELECT d.id AS delivery, e.id AS e_id, e.tenant_id AS e_tenant_id, e.account_id AS e_account_id,
                       e.url AS e_url, e.state AS e_state, e.state_since AS e_state_since,
                       e.secret_version AS e_secret_version, e.secret_since AS e_secret_since,
                       e.created_at AS e_created_at
                FROM webhook_endpoint e
                CROSS JOIN LATERAL (
                    SELECT id, next_attempt_at FROM webhook_delivery
                    WHERE endpoint_id = e.id AND state = 'PENDING' AND next_attempt_at <= :now
                    ORDER BY next_attempt_at LIMIT :each FOR UPDATE SKIP LOCKED) d
                WHERE e.state = 'ACTIVE' AND e.id <> ALL (CAST(:except AS uuid[]))
                ORDER BY d.next_attempt_at LIMIT :limit)
            UPDATE webhook_delivery SET next_attempt_at = :lease
            FROM due WHERE webhook_delivery.id = due.delivery
            RETURNING webhook_delivery.*, due.*
            """;

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;
    private final Traces traces;

    JdbcDeliveryStore(JdbcClient jdbc, EveryTenant everyTenant, Traces traces) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
        this.traces = traces;
    }

    @Override
    public void add(WebhookDelivery delivery) {
        jdbc.sql("""
                        INSERT INTO webhook_delivery
                            (id, tenant_id, endpoint_id, event_id, event_type, body, created_at,
                             state, state_since, attempts, next_attempt_at, last_answer, traceparent)
                        VALUES (:id, :tenant, :endpoint, :event, :type, :body, :createdAt,
                                :state, :stateSince, :attempts, :next, :answer, :trace)
                        ON CONFLICT (endpoint_id, event_id) DO NOTHING
                        """)
                .param("id", delivery.id())
                .param("tenant", delivery.tenant())
                .param("endpoint", delivery.endpoint())
                .param("event", delivery.event())
                .param("type", delivery.eventType())
                .param("body", delivery.body())
                .param("createdAt", Timestamp.from(delivery.createdAt()))
                .param("state", delivery.state().name())
                .param("stateSince", Timestamp.from(delivery.stateSince()))
                .param("attempts", delivery.attempts())
                .param("next", timestamp(delivery.nextAttemptAt()))
                .param("answer", delivery.lastAnswer())
                .param("trace", traces.current())
                .update();
    }

    @Override
    public Optional<WebhookDelivery> lock(UUID tenant, UUID endpoint, UUID id) {
        return jdbc.sql("""
                        SELECT * FROM webhook_delivery
                        WHERE tenant_id = :tenant AND endpoint_id = :endpoint AND id = :id FOR UPDATE
                        """)
                .param("tenant", tenant)
                .param("endpoint", endpoint)
                .param("id", id)
                .query(JdbcDeliveryStore::delivery)
                .optional();
    }

    @Override
    public List<WebhookDelivery> of(UUID tenant, UUID endpoint, State state, UUID after, int limit) {
        return jdbc.sql("""
                        SELECT * FROM webhook_delivery
                        WHERE tenant_id = :tenant AND endpoint_id = :endpoint
                          AND (CAST(:state AS text) IS NULL OR state = :state)
                          AND (CAST(:after AS uuid) IS NULL OR id > :after)
                        ORDER BY id LIMIT :limit
                        """)
                .param("tenant", tenant)
                .param("endpoint", endpoint)
                .param("state", state == null ? null : state.name())
                .param("after", after)
                .param("limit", limit)
                .query(JdbcDeliveryStore::delivery)
                .list();
    }

    @Override
    public void save(WebhookDelivery delivery) {
        jdbc.sql("""
                        UPDATE webhook_delivery
                        SET state = :state, state_since = :stateSince, attempts = :attempts,
                            next_attempt_at = :next, last_answer = :answer
                        WHERE tenant_id = :tenant AND id = :id
                        """)
                .param("state", delivery.state().name())
                .param("stateSince", Timestamp.from(delivery.stateSince()))
                .param("attempts", delivery.attempts())
                .param("next", timestamp(delivery.nextAttemptAt()))
                .param("answer", delivery.lastAnswer())
                .param("tenant", delivery.tenant())
                .param("id", delivery.id())
                .update();
    }

    @Override
    public List<Due> claim(Instant now, Instant leaseUntil, int perEndpoint, int limit, Set<UUID> except) {
        return everyTenant
                .jdbc()
                .sql(CLAIM)
                .param("now", timestamp(now))
                .param("lease", timestamp(leaseUntil))
                .param("each", perEndpoint)
                .param("limit", limit)
                .param("except", except.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")))
                .query((rs, row) ->
                        new Due(delivery(rs, row), JdbcEndpointStore.endpoint(rs, "e_"), rs.getString("traceparent")))
                .list();
    }

    @Override
    public int forget(Instant cutoff, int limit) {
        return everyTenant
                .jdbc()
                .sql("""
                        DELETE FROM webhook_delivery d
                        USING (SELECT id FROM webhook_delivery WHERE created_at < :cutoff
                               ORDER BY created_at LIMIT :limit FOR UPDATE SKIP LOCKED) old
                        WHERE d.id = old.id
                        """)
                .param("cutoff", timestamp(cutoff))
                .param("limit", limit)
                .update();
    }

    private static WebhookDelivery delivery(ResultSet rs, int rowNum) throws SQLException {
        Timestamp next = rs.getTimestamp("next_attempt_at");
        return new WebhookDelivery(
                rs.getObject("id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getObject("endpoint_id", UUID.class),
                rs.getObject("event_id", UUID.class),
                rs.getString("event_type"),
                rs.getString("body"),
                rs.getTimestamp("created_at").toInstant(),
                State.valueOf(rs.getString("state")),
                rs.getTimestamp("state_since").toInstant(),
                rs.getInt("attempts"),
                next == null ? null : next.toInstant(),
                rs.getString("last_answer"));
    }

    private static Timestamp timestamp(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
