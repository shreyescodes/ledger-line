package dev.ledgerline.payment.application;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.PaymentStore.Returned;
import dev.ledgerline.payment.domain.Chargeback;
import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.Incident.Kind;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PspAnswer;
import java.util.Optional;
import java.util.UUID;

/**
 * Handles what the PSP tells us by webhook (ADR-0022). The signature has been checked already.
 *
 * <p>The event's id and its effect are saved in one transaction, so an event is handled exactly
 * once however often it is delivered. The slow part, talking to the ledger, comes afterwards: the
 * PSP only waits for us to save it.
 */
public final class WebhookService {

    private final Transactions transactions;
    private final WebhookEvents events;
    private final PaymentStore payments;
    private final ChargebackStore chargebacks;
    private final PaymentChanges changes;
    private final PaymentDispatcher dispatcher;

    public WebhookService(
            Transactions transactions,
            WebhookEvents events,
            PaymentStore payments,
            ChargebackStore chargebacks,
            PaymentChanges changes,
            PaymentDispatcher dispatcher) {
        this.transactions = transactions;
        this.events = events;
        this.payments = payments;
        this.chargebacks = chargebacks;
        this.changes = changes;
        this.dispatcher = dispatcher;
    }

    /**
     * The PSP decided about a payment, or says it hasn't yet.
     *
     * @param answer {@code Processing} is no news and changes nothing, so it doesn't matter if it
     *     arrives after the result
     */
    public void paymentUpdated(UUID event, PaymentId id, PspAnswer answer) {
        boolean moved = transactions.inTransaction(() -> {
            if (!events.record(event, "payment.updated", id, changes.now())
                    || !(answer instanceof PspAnswer.Definite definite)) {
                return false;
            }
            Optional<Payment> before = payments.lock(id);
            if (before.isEmpty()) {
                unknownPayment(id, "the PSP says " + answer);
                return false;
            }
            return !changes.settle(id, definite, "a webhook", changes.now()).equals(before.get());
        });
        if (moved) {
            dispatcher.wake(id);
        }
    }

    /** The payer's bank took the money back. {@link ChargebackProcessor} posts it. */
    public void chargedBack(UUID event, UUID chargebackId, PaymentId id, Money amount, Money fee) {
        transactions.inTransaction(() -> {
            if (!events.record(event, "chargeback.created", id, changes.now())) {
                return null;
            }
            // The lock also keeps a refund from being accepted at the same moment.
            Optional<Payment> payment = payments.lock(id);
            if (payment.isEmpty()) {
                unknownPayment(id, "the PSP reports chargeback " + chargebackId + " of " + amount);
                return null;
            }
            save(payment.get(), chargebackId, amount, fee);
            return null;
        });
    }

    private void save(Payment payment, UUID chargebackId, Money amount, Money fee) {
        Returned before = payments.returned(payment);
        Chargeback chargeback = Chargeback.received(chargebackId, payment, amount, fee, changes.now());
        Money paid = payment.terms().amount();
        boolean plausible = amount.currency().equals(paid.currency())
                && fee.currency().equals(paid.currency())
                && amount.amount() <= paid.amount() - before.chargebacks();
        if (!chargebacks.insert(plausible ? chargeback : chargeback.finished(Chargeback.State.NEEDS_REVIEW))) {
            return;
        }
        if (!plausible) {
            changes.open(Incident.about(
                    payment,
                    Kind.CHARGEBACK_NOT_POSTED,
                    "chargeback %s of %s doesn't fit the payment of %s".formatted(chargebackId, amount, paid)));
        } else if (before.refunds() + amount.amount() > paid.amount()) {
            // It is posted all the same: the PSP takes this money whether we like it or not.
            changes.open(Incident.about(
                    payment,
                    Kind.REFUNDED_AND_CHARGED_BACK,
                    "chargeback %s of %s on top of refunds of %s"
                            .formatted(chargebackId, amount, Money.of(before.refunds(), paid.currency()))));
        }
    }

    private void unknownPayment(PaymentId id, String detail) {
        changes.open(new Incident(null, id.value(), Kind.UNKNOWN_PAYMENT, detail));
    }
}
