package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface PaymentStore {

    /** Adds a payment, as part of the current trace. */
    void insert(Payment payment);

    Optional<Payment> find(PaymentId id);

    /**
     * Whose payment this is, looking at every tenant's. Only for callers that can't know, such as a
     * webhook from the PSP.
     */
    Optional<TenantId> tenantOf(PaymentId id);

    Optional<Payment> find(TenantId tenant, PaymentId id);

    /** Payments the PSP knows under this reference. It should be one, but that is up to the PSP. */
    List<Payment> findByPspRef(TenantId tenant, String pspRef);

    /**
     * Newest IDs first; the exclusive cursor is the last ID of the preceding page.
     *
     * @param status null for all
     */
    List<Payment> recent(TenantId tenant, PaymentState status, PaymentId before, int limit);

    /**
     * Payments whose outcome is unknown and that are no longer asked about, by id.
     *
     * @param after where the previous page ended; null for the first one
     */
    List<Payment> escalated(TenantId tenant, PaymentId after, int limit);

    /** Reads a payment and keeps anyone else from changing it until the transaction ends. */
    Optional<Payment> lock(PaymentId id);

    void save(Payment payment);

    /** Every state the payment has been in, oldest first. */
    List<Transition> history(PaymentId id);

    /** What has been given back of a payment already, or is on its way back. */
    Returned returned(Payment payment);

    /**
     * Takes one payment if nobody else has it, by moving its next attempt to {@code leaseUntil}.
     * Empty if it isn't due.
     */
    Optional<Claimed> claim(PaymentId id, Instant now, Instant leaseUntil);

    /** Takes payments that are due, except those queued for the PSP. Longest overdue first. */
    List<Claimed> claimDue(Instant now, Instant leaseUntil, int limit);

    /** Takes payments queued for the PSP, oldest first. */
    List<Claimed> claimQueued(Instant now, Instant leaseUntil, int limit);

    /** Takes queued payments that were created before {@code cutoff}. */
    List<Claimed> claimExpired(Instant now, Instant cutoff, Instant leaseUntil, int limit);

    /**
     * A payment to work on.
     *
     * @param trace the trace of the request that created it, which all work on it belongs to, however
     *     much later. Null if there is none
     */
    record Claimed(Payment payment, String trace) {}

    /**
     * One step of a payment.
     *
     * @param from null for the first one
     */
    record Transition(PaymentState from, PaymentState to, String cause, Instant at) {}

    /**
     * Amounts in minor units of the payment's currency.
     *
     * @param refunds refunds that were made or may still be made
     * @param chargebacks what the payer's bank took back
     */
    record Returned(long refunds, long chargebacks) {

        public long total() {
            return Math.addExact(refunds, chargebacks);
        }
    }
}
