package dev.ledgerline.ledger.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import java.io.Serial;

/** Another request with this key is still running. Nothing was done; the client can retry. */
public final class IdempotencyKeyInUseException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public IdempotencyKeyInUseException(IdempotencyKey key) {
        super("a request with idempotency key " + key + " is still being processed");
    }
}
