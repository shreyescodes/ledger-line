package dev.ledgerline.payment.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;

/** The key belongs to a different request. */
public final class KeyReusedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public KeyReusedException(IdempotencyKey key) {
        super("idempotency key " + key + " was used for a different request");
    }
}
