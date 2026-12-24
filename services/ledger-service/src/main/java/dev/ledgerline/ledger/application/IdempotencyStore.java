package dev.ledgerline.ledger.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.ledger.domain.TenantId;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * The authoritative record of which requests were already handled (I6, I7). {@link #claim} and
 * {@link #complete} must run in the same database transaction as the request's work.
 */
public interface IdempotencyStore {

    /**
     * Claims a key for the current transaction. If another transaction is using the key, waits for
     * it to finish.
     *
     * @return empty if the caller now owns the key and must do the work; otherwise the earlier
     *     request and its response
     * @throws IdempotencyKeyInUseException if the other request is still running after {@code maxWait}
     */
    Optional<Handled> claim(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Instant now,
            Instant expiresAt,
            Duration maxWait);

    /** Stores the response for a key claimed in this transaction. */
    void complete(TenantId tenant, IdempotencyKey key, StoredResponse response);

    /**
     * Forgets up to {@code limit} keys that expired before {@code now}.
     *
     * @return how many were deleted
     */
    int deleteExpired(Instant now, int limit);

    record Handled(RequestFingerprint fingerprint, StoredResponse response) {}
}
