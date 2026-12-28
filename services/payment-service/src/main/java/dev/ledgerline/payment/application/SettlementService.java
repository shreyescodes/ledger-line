package dev.ledgerline.payment.application;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentException.UnknownPayment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentOutcome;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PspAnswer;
import dev.ledgerline.payment.domain.TenantId;
import java.util.List;
import java.util.Optional;

/**
 * Takes what reconciliation read in the PSP's settlement files and settles payments whose outcome
 * was still unknown (DOMAIN.md §7.3, ADR-0027). Telling it the same thing again changes nothing.
 */
public final class SettlementService {

    private final Transactions transactions;
    private final PaymentStore payments;
    private final PaymentChanges changes;
    private final PaymentSaga saga;
    private final PaymentDispatcher dispatcher;
    private final PaymentWatch watch;
    private final AuditTrail audit;

    public SettlementService(
            Transactions transactions,
            PaymentStore payments,
            PaymentChanges changes,
            PaymentSaga saga,
            PaymentDispatcher dispatcher,
            PaymentWatch watch,
            AuditTrail audit) {
        this.transactions = transactions;
        this.payments = payments;
        this.changes = changes;
        this.saga = saga;
        this.dispatcher = dispatcher;
        this.watch = watch;
        this.audit = audit;
    }

    /** What the files say about one payment. */
    public sealed interface Finding {

        /** A file lists it: the PSP executed it, and moved this amount. */
        record Settled(String pspRef, Money amount) implements Finding {}

        /** No file has it so far, but a later one may. */
        record NotYet() implements Finding {}

        /** No file has it, and it is too late for one that does. */
        record Never() implements Finding {}
    }

    /**
     * Where a payment stands after a finding.
     *
     * @param changed whether the finding decided something that was open
     */
    public record Outcome(Payment payment, boolean changed) {}

    private record Evidence(PspAnswer.Definite answer, String source) {}

    /** Applies a finding, and waits a little for the payment to finish if that settled it. */
    public Outcome apply(TenantId tenant, PaymentId id, Finding finding) {
        return PaymentScope.call(tenant, id, () -> applied(tenant, id, finding));
    }

    private Outcome applied(TenantId tenant, PaymentId id, Finding finding) {
        Payment payment = payments.find(tenant, id).orElseThrow(() -> new UnknownPayment(id));
        Optional<Evidence> evidence = evidence(payment, finding);
        if (evidence.isEmpty() || !settle(id, evidence.get())) {
            return new Outcome(payments.find(tenant, id).orElse(payment), false);
        }
        dispatcher.wake(tenant, id);
        return new Outcome(watch.follow(id, null), true);
    }

    /** Payments that the saga gave up asking about, by id. */
    public List<Payment> unresolved(TenantId tenant, PaymentId after, int limit) {
        return payments.escalated(tenant, after, limit);
    }

    /** Payments that the PSP told us it knows under this reference. */
    public List<Payment> withPspRef(TenantId tenant, String pspRef) {
        return payments.findByPspRef(tenant, pspRef);
    }

    private Optional<Evidence> evidence(Payment payment, Finding finding) {
        if (finding instanceof Finding.Settled(var pspRef, var amount)) {
            return Optional.of(new Evidence(new PspAnswer.Succeeded(pspRef, amount), "the settlement file"));
        }
        if (payment.state() != PaymentState.PSP_UNKNOWN) {
            return Optional.empty();
        }
        // Giving money back can't be undone, so the PSP is asked once more before that. What it says
        // about the payment counts for more than what its files leave out.
        return switch (saga.inquire(payment)) {
            case PspAnswer.Definite answer -> Optional.of(new Evidence(answer, "a status check"));
            case PspAnswer.NoAnswer _, PspAnswer.NeverSent _
            when finding instanceof Finding.Never ->
                Optional.of(new Evidence(
                        new PspAnswer.Declined(PaymentOutcome.NEVER_SETTLED_BY_THE_PSP), "the settlement files"));
            case PspAnswer.NoAnswer _, PspAnswer.NeverSent _, PspAnswer.NotFound _, PspAnswer.Processing _ ->
                Optional.empty();
        };
    }

    private boolean settle(PaymentId id, Evidence evidence) {
        return transactions.inTransaction(() -> {
            Payment before = payments.lock(id).orElseThrow(() -> new UnknownPayment(id));
            boolean settled = !changes.settle(id, evidence.answer(), evidence.source(), changes.now())
                    .equals(before);
            if (settled) {
                audit.changed("payment " + id);
            }
            return settled;
        });
    }
}
