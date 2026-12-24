package dev.ledgerline.ledger.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.ledger.domain.LedgerException;
import dev.ledgerline.ledger.domain.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Makes a request safe to retry (invariant I6, ADR-0015): the same key and payload give the same
 * response, and the effect happens exactly once.
 *
 * <p>Claiming the key, doing the work and storing the response share <b>one</b> database
 * transaction. So there is no moment where the work is done but the key doesn't know it, and a
 * crash at any point leaves nothing behind for the retry to trip over.
 */
public final class IdempotentRequests {

    private final LedgerTransactions transactions;
    private final IdempotencyStore store;
    private final Clock clock;
    private final IdempotencyOptions options;

    public IdempotentRequests(
            LedgerTransactions transactions, IdempotencyStore store, Clock clock, IdempotencyOptions options) {
        this.transactions = transactions;
        this.store = store;
        this.clock = clock;
        this.options = options;
    }

    /**
     * Runs {@code work} if this key is new, or returns the response it gave the first time.
     *
     * <p>A refusal by the ledger is an answer too, and it is stored like any other. Otherwise a
     * delayed duplicate of a refused hold could succeed later, after the client gave up on it. Any
     * other exception rolls everything back, key included, so a retry starts afresh.
     *
     * @param work does the request and returns its response; may run more than once if it loses a
     *     race, but only one run commits
     * @param refusal turns a refusal by the ledger into the response to store
     * @throws IdempotencyKeyReusedException if the key was used for a different request
     * @throws IdempotencyKeyInUseException if the first request with this key is still running
     */
    public Reply handle(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Supplier<StoredResponse> work,
            Function<LedgerException, StoredResponse> refusal) {
        return transactions.inTransaction(() -> {
            Instant now = Instant.now(clock);
            Optional<IdempotencyStore.Handled> earlier =
                    store.claim(tenant, key, fingerprint, now, now.plus(options.ttl()), options.maxWait());
            if (earlier.isPresent()) {
                if (!earlier.get().fingerprint().equals(fingerprint)) {
                    throw new IdempotencyKeyReusedException(key);
                }
                return new Reply(earlier.get().response(), true);
            }
            StoredResponse response;
            try {
                response = transactions.undoingOnFailure(work);
            } catch (LedgerException e) {
                response = refusal.apply(e);
            }
            store.complete(tenant, key, response);
            return new Reply(response, false);
        });
    }

    /** Forgets keys past their time to live. Returns how many, at most {@code limit}. */
    public int forgetExpired(int limit) {
        return store.deleteExpired(Instant.now(clock), limit);
    }

    /**
     * What to send back.
     *
     * @param replayed true if this is the stored answer to an earlier request
     */
    public record Reply(StoredResponse response, boolean replayed) {}
}
