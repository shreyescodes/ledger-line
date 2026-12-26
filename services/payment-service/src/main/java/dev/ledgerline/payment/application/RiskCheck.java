package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.PaymentTerms;

/**
 * Decides whether a payment may go ahead. A fraud-scoring service can be plugged in here later, fed
 * by the ledger's events.
 */
@FunctionalInterface
public interface RiskCheck {

    boolean allows(PaymentTerms payment);
}
