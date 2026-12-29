package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Payment;

/** Counts what becomes of payments. */
public interface PaymentMeter {

    /** The payment reached its final state, and that is committed. */
    void finished(Payment payment);
}
