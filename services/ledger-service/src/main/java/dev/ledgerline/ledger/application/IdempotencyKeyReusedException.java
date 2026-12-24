package dev.ledgerline.ledger.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import java.io.Serial;

/** The key already belongs to a different request. A client bug: every new request needs a new key. */
public final class IdempotencyKeyReusedException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public IdempotencyKeyReusedException(IdempotencyKey key) {
        super("idempotency key " + key + " was already used for a different request");
    }
}
