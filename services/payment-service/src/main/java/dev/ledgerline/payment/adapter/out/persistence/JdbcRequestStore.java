package dev.ledgerline.payment.adapter.out.persistence;

import static dev.ledgerline.payment.adapter.out.persistence.Columns.timestamp;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.payment.application.RequestStore;
import dev.ledgerline.payment.application.StoredResponse;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.tenancy.EveryTenant;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcRequestStore implements RequestStore {

    private final JdbcClient jdbc;
    private final EveryTenant everyTenant;

    JdbcRequestStore(JdbcClient jdbc, EveryTenant everyTenant) {
        this.jdbc = jdbc;
        this.everyTenant = everyTenant;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Earlier> begin(TenantId tenant, IdempotencyKey key) {
        // There may be no row to lock yet, so this locks the key itself. Two different keys with the
        // same hash would only wait for each other.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", tenant + " " + key)
                .query((_, _) -> true)
                .single();
        return jdbc.sql("""
                        SELECT request_hash, payment_id, response_status, response_location, response_body
                        FROM payment_request WHERE tenant_id = :tenant AND key = :key
                        """)
                .param("tenant", tenant.value())
                .param("key", key.value())
                .query((rs, _) -> {
                    UUID payment = rs.getObject("payment_id", UUID.class);
                    return new Earlier(
                            RequestFingerprint.ofBytes(rs.getBytes("request_hash")),
                            payment == null ? null : new PaymentId(payment),
                            rs.getString("response_body") == null ? null : response(rs, 0));
                })
                .optional();
    }

    @Override
    public void insert(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            PaymentId payment,
            StoredResponse response,
            Instant now) {
        jdbc.sql("""
                        INSERT INTO payment_request
                            (tenant_id, key, request_hash, payment_id, response_status, response_location,
                             response_body, created_at)
                        VALUES (:tenant, :key, :hash, :payment, :status, :location, :body, :now)
                        """)
                .param("tenant", tenant.value())
                .param("key", key.value())
                .param("hash", fingerprint.toBytes())
                .param("payment", payment == null ? null : payment.value())
                .param("status", response == null ? null : response.status())
                .param("location", response == null ? null : response.location())
                .param("body", response == null ? null : response.body())
                .param("now", timestamp(now))
                .update();
    }

    @Override
    public StoredResponse complete(TenantId tenant, IdempotencyKey key, StoredResponse response) {
        // Of several updates at once the first one wins. The others wait for its row lock, then see
        // that there is a response and change nothing.
        jdbc.sql("""
                        UPDATE payment_request
                        SET response_status = :status, response_location = :location, response_body = :body
                        WHERE tenant_id = :tenant AND key = :key AND response_body IS NULL
                        """)
                .param("status", response.status())
                .param("location", response.location())
                .param("body", response.body())
                .param("tenant", tenant.value())
                .param("key", key.value())
                .update();
        return jdbc.sql("""
                        SELECT response_status, response_location, response_body
                        FROM payment_request WHERE tenant_id = :tenant AND key = :key
                        """)
                .param("tenant", tenant.value())
                .param("key", key.value())
                .query(JdbcRequestStore::response)
                .single();
    }

    @Override
    public int deleteOlderThan(Instant cutoff, int limit) {
        return everyTenant
                .jdbc()
                .sql("""
                        DELETE FROM payment_request r
                        USING (SELECT tenant_id, key FROM payment_request WHERE created_at < :cutoff
                               ORDER BY created_at LIMIT :limit FOR UPDATE SKIP LOCKED) old
                        WHERE r.tenant_id = old.tenant_id AND r.key = old.key
                        """)
                .param("cutoff", timestamp(cutoff))
                .param("limit", limit)
                .update();
    }

    private static StoredResponse response(ResultSet rs, int rowNum) throws SQLException {
        return new StoredResponse(
                rs.getInt("response_status"), rs.getString("response_location"), rs.getString("response_body"));
    }
}
