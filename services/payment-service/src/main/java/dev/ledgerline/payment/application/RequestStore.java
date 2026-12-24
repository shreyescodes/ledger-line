package dev.ledgerline.payment.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import java.time.Instant;
import java.util.Optional;

/** Idempotency keys of the public API, and what was answered (I6, ADR-0023). */
public interface RequestStore {

    /**
     * Makes sure no other request with this key gets past this point until the transaction ends.
     *
     * @return what an earlier request with this key did; empty if there was none
     */
    Optional<Earlier> begin(TenantId tenant, IdempotencyKey key);

    /**
     * Saves the key.
     *
     * @param payment null if the request was refused
     * @param response null if it isn't known yet, which needs a payment
     */
    void insert(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            PaymentId payment,
            StoredResponse response,
            Instant now);

    /**
     * Saves the response, unless there is one already.
     *
     * @return the one that counts: the first
     */
    StoredResponse complete(TenantId tenant, IdempotencyKey key, StoredResponse response);

    /** Returns how many were deleted. */
    int deleteOlderThan(Instant cutoff, int limit);

    /**
     * An earlier request.
     *
     * @param payment null if it was refused
     * @param response null if none was sent yet
     */
    record Earlier(RequestFingerprint fingerprint, PaymentId payment, StoredResponse response) {}
}
