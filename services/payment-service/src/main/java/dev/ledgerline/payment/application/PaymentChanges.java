package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PspAnswer;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.function.UnaryOperator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The only way a payment changes after it was created: read it under a lock, change it, save it.
 * Its final event is written in the same transaction (I8).
 */
public final class PaymentChanges {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentChanges.class);

    private final Transactions transactions;
    private final PaymentStore payments;
    private final PaymentEvents events;
    private final Incidents incidents;
    private final PaymentMeter meter;
    private final Clock clock;

    public PaymentChanges(
            Transactions transactions,
            PaymentStore payments,
            PaymentEvents events,
            Incidents incidents,
            PaymentMeter meter,
            Clock clock) {
        this.transactions = transactions;
        this.payments = payments;
        this.events = events;
        this.incidents = incidents;
        this.meter = meter;
        this.clock = clock;
    }

    /** The current time in the database's precision, so a saved payment equals the one in memory. */
    public Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    /**
     * Changes a payment.
     *
     * @param change gets the payment as it is now, which may not be what the caller last saw, and
     *     returns it unchanged if there is nothing to do any more
     */
    public Payment change(PaymentId id, UnaryOperator<Payment> change) {
        return transactions.inTransaction(() -> {
            Payment before = locked(id);
            Payment after = change.apply(before);
            if (after.equals(before)) {
                return before;
            }
            payments.save(after);
            if (after.state().isFinal() && !before.state().isFinal()) {
                events.finished(after);
                transactions.afterCommit(() -> report(after));
            }
            return after;
        });
    }

    /**
     * Applies what the PSP decided, whoever told us: the answer to our request, a status check or a
     * webhook. A repeated answer changes nothing. One that contradicts what we know changes nothing
     * either, and opens an incident (invariant I14).
     *
     * @param due when the next step is due: now, or later if the caller is about to do it itself
     */
    public Payment settle(PaymentId id, PspAnswer.Definite answer, String source, Instant due) {
        return change(id, payment -> switch (payment.effectOf(answer)) {
            case APPLIES -> {
                Payment settled = payment.answered(answer, source, now());
                yield settled.state().isFinal() ? settled : settled.leasedUntil(due);
            }
            case KNOWN -> payment;
            case CONTRADICTS -> {
                String detail = "%s says %s, but the payment of %s is %s"
                        .formatted(source, answer, payment.terms().amount(), payment.state());
                open(Incident.about(payment, Incident.Kind.CONTRADICTING_OUTCOME, detail));
                yield payment;
            }
        });
    }

    /** Joins the caller's transaction, or uses one of its own. */
    public void open(Incident incident) {
        transactions.inTransaction(() -> {
            incidents.open(incident, now());
            return null;
        });
    }

    private void report(Payment payment) {
        meter.finished(payment);
        LOG.info(
                "{} {} after {}{}",
                payment.terms().type(),
                payment.outcome(),
                payment.age(),
                payment.failureCode() == null ? "" : ": " + payment.failureCode());
    }

    private Payment locked(PaymentId id) {
        return payments.lock(id).orElseThrow(() -> new IllegalStateException("payment " + id + " disappeared"));
    }
}
