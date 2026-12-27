package dev.ledgerline.ledger.adapter.out.persistence;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.ledger.application.IdempotencyKeyInUseException;
import dev.ledgerline.ledger.application.IdempotencyStore;
import dev.ledgerline.ledger.application.StoredResponse;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.tenancy.EveryTenant;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotency keys in Postgres. The primary key does the hard part: when two transactions insert
 * the same key, the second one waits until the first commits (then it sees the stored response) or
 * rolls back (then it owns the key and does the work).
 */
@Repository
class JdbcIdempotencyStore implements IdempotencyStore {

    private static final String LOCK_TIMED_OUT = "55P03";
    private static final int CLAIM_ATTEMPTS = 3;

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final EveryTenant everyTenant;

    JdbcIdempotencyStore(JdbcClient jdbc, JdbcTemplate template, EveryTenant everyTenant) {
        this.jdbc = jdbc;
        this.template = template;
        this.everyTenant = everyTenant;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Handled> claim(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Instant now,
            Instant expiresAt,
            Duration maxWait) {
        for (int attempt = 1; attempt <= CLAIM_ATTEMPTS; attempt++) {
            if (insert(tenant, key, fingerprint, now, expiresAt, maxWait)) {
                return Optional.empty();
            }
            Optional<Handled> earlier = find(tenant, key);
            if (earlier.isPresent()) {
                return earlier;
            }
            // The cleanup job deleted the key between the two statements, so it is free again.
        }
        throw new IllegalStateException("idempotency key " + key + " kept disappearing while it was claimed");
    }

    private boolean insert(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Instant now,
            Instant expiresAt,
            Duration maxWait) {
        // Only the wait for the key is limited, not the row locks that postings take later.
        template.queryForObject(
                "SELECT set_config('lock_timeout', ?, true)", String.class, Long.toString(maxWait.toMillis()));
        int inserted;
        try {
            inserted = jdbc.sql("""
                            INSERT INTO idempotency_key
                                (tenant_id, key, request_hash, status, created_at, expires_at)
                            VALUES (:tenant, :key, :hash, 'IN_PROGRESS', :now, :expiresAt)
                            ON CONFLICT (tenant_id, key) DO NOTHING
                            """)
                    .param("tenant", tenant.value())
                    .param("key", key.value())
                    .param("hash", fingerprint.toBytes())
                    .param("now", Timestamp.from(now))
                    .param("expiresAt", Timestamp.from(expiresAt))
                    .update();
        } catch (DataAccessException e) {
            if (e.getRootCause() instanceof SQLException sql && LOCK_TIMED_OUT.equals(sql.getSQLState())) {
                // Deliberately without the cause: waiting again right away would be pointless, so
                // this must not look like a lost race to ConcurrencyRetry.
                throw new IdempotencyKeyInUseException(key);
            }
            throw e;
        }
        template.execute("SET LOCAL lock_timeout TO DEFAULT");
        return inserted == 1;
    }

    private Optional<Handled> find(TenantId tenant, IdempotencyKey key) {
        return jdbc.sql("""
                        SELECT request_hash, status, response_status, response_location, response_body
                        FROM idempotency_key WHERE tenant_id = :tenant AND key = :key
                        """)
                .param("tenant", tenant.value())
                .param("key", key.value())
                .query((rs, n) -> {
                    if (!"COMPLETED".equals(rs.getString("status"))) {
                        // Claim and completion commit together, so nobody can ever see this.
                        throw new IllegalStateException("idempotency key " + key + " was committed without a response");
                    }
                    return new Handled(
                            RequestFingerprint.ofBytes(rs.getBytes("request_hash")),
                            new StoredResponse(
                                    rs.getInt("response_status"),
                                    rs.getString("response_location"),
                                    rs.getString("response_body")));
                })
                .optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(TenantId tenant, IdempotencyKey key, StoredResponse response) {
        int updated = jdbc.sql("""
                        UPDATE idempotency_key
                        SET status = 'COMPLETED', response_status = :status, response_location = :location,
                            response_body = :body
                        WHERE tenant_id = :tenant AND key = :key AND status = 'IN_PROGRESS'
                        """)
                .param("status", response.status())
                .param("location", response.location())
                .param("body", response.body())
                .param("tenant", tenant.value())
                .param("key", key.value())
                .update();
        if (updated != 1) {
            throw new IllegalStateException("idempotency key " + key + " wasn't claimed by this transaction");
        }
    }

    @Override
    public int deleteExpired(Instant now, int limit) {
        // SKIP LOCKED: several instances can clean up at once without waiting for each other.
        return everyTenant
                .jdbc()
                .sql("""
                        DELETE FROM idempotency_key k
                        USING (SELECT tenant_id, key FROM idempotency_key
                               WHERE expires_at <= :now
                               ORDER BY expires_at
                               LIMIT :limit
                               FOR UPDATE SKIP LOCKED) expired
                        WHERE k.tenant_id = expired.tenant_id AND k.key = expired.key
                        """)
                .param("now", Timestamp.from(now))
                .param("limit", limit)
                .update();
    }
}
