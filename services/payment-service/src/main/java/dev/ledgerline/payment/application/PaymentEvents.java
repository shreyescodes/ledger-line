package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Payment;

/** Tells other services what became of a payment. Call it in the transaction that decides it (I8). */
public interface PaymentEvents {

    /** Publishes the result of a payment that has just reached a final state. */
    void finished(Payment payment);
}
