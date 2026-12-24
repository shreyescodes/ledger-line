package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Chargeback;
import java.time.Instant;
import java.util.List;

public interface ChargebackStore {

    /** Returns false if it is known already. */
    boolean insert(Chargeback chargeback);

    void save(Chargeback chargeback);

    /** Takes chargebacks that are due, by moving their next attempt to {@code leaseUntil}. */
    List<Chargeback> claimDue(Instant now, Instant leaseUntil, int limit);
}
