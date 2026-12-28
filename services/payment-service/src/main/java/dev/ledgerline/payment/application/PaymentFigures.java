package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.PaymentState;
import java.time.Instant;
import java.util.Map;

/** What isn't finished right now, for all tenants together. It doesn't say whose it is. */
public interface PaymentFigures {

    /** Payments that aren't in a final state. States without any are left out. */
    Map<PaymentState, Open> openPayments();

    /** Incidents that nobody has resolved. Kinds without any are left out. */
    Map<Incident.Kind, Integer> openIncidents();

    /**
     * Payments in one state.
     *
     * @param escalated how many of them are no longer worked on until a person or a settlement file
     *     says what happened
     * @param oldest when the oldest of them was created
     */
    record Open(int payments, int escalated, Instant oldest) {}
}
