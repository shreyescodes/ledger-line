package dev.ledgerline.payment.application;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.payment.application.PaymentStore.Returned;
import dev.ledgerline.payment.domain.Chargeback;
import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.Incident.Kind;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PspAnswer;
import dev.ledgerline.payment.domain.TenantId;
import java.util.Optional;
import java.util.UUID;

/**
 * Handles what the PSP tells us by webhook (ADR-0022). The signature has been checked already.
 *
 * <p>The event's id and its effect are saved in one transaction, so an event is handled exactly
 * once however often it is delivered. The slow part, talking to the ledger, comes afterwards: the
 * PSP only waits for us to save it.
 *
 * <p>The PSP knows nothing of our tenants. So whose payment it is gets looked up first, and
 * everything after that happens in that tenant's scope.
 */
public final class WebhookService {

    private final Transactions transactions;
    private final WebhookEvents events;
    private final PaymentStore payments;
    private final ChargebackStore chargebacks;
    private final PaymentChanges changes;
    private final PaymentDispatcher dispatcher;
    private final UnknownPayments unknown;

    public WebhookService(
            Transactions transactions,
            WebhookEvents events,
            PaymentStore payments,
            ChargebackStore chargebacks,
            PaymentChanges changes,
            PaymentDispatcher dispatcher,
            UnknownPayments unknown) {
        this.transactions = transactions;
        this.events = events;
        this.payments = payments;
        this.chargebacks = chargebacks;
        this.changes = changes;
        this.dispatcher = dispatcher;
        this.unknown = unknown;
    }

    /**
     * The PSP decided about a payment, or says it hasn't yet.
     *
     * @param answer {@code Processing} is no news and changes nothing, so it doesn't matter if it
     *     arrives after the result
     */
    public void paymentUpdated(UUID event, PaymentId id, PspAnswer answer) {
        if (!(answer instanceof PspAnswer.Definite definite)) {
            return;
        }
        String type = "payment.updated";
        Optional<TenantId> tenant = payments.tenantOf(id);
        if (tenant.isEmpty()) {
            unknown.report(event, type, id, "the PSP says " + answer, changes.now());
            return;
        }
        boolean moved = TenantScope.call(
                tenant.get().value(),
                () -> transactions.inTransaction(() -> {
                    if (!events.record(event, type, tenant.get(), id, changes.now())) {
                        return false;
                    }
                    Payment before = payments.lock(id).orElseThrow();
                    return !changes.settle(id, definite, "a webhook", changes.now())
                            .equals(before);
                }));
        if (moved) {
            dispatcher.wake(tenant.get(), id);
        }
    }

    /** The payer's bank took the money back. {@link ChargebackProcessor} posts it. */
    public void chargedBack(UUID event, UUID chargebackId, PaymentId id, Money amount, Money fee) {
        String type = "chargeback.created";
        Optional<TenantId> tenant = payments.tenantOf(id);
        if (tenant.isEmpty()) {
            String detail = "the PSP reports chargeback " + chargebackId + " of " + amount;
            unknown.report(event, type, id, detail, changes.now());
            return;
        }
        TenantScope.run(
                tenant.get().value(),
                () -> transactions.inTransaction(() -> {
                    if (events.record(event, type, tenant.get(), id, changes.now())) {
                        // The lock also keeps a refund from being accepted at the same moment.
                        save(payments.lock(id).orElseThrow(), chargebackId, amount, fee);
                    }
                    return null;
                }));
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
}
