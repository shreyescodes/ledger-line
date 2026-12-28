package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.CollectRequest;

/** Tells other services about collect requests. Call it in the transaction that makes the change (I8). */
public interface CollectEvents {

    /** Publishes a new request, or what became of one. */
    void changed(CollectRequest request);
}
