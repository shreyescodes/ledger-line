package dev.ledgerline.payment.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentOutcome;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.Posting;
import dev.ledgerline.payment.domain.PspAnswer;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.random.RandomGenerator;

/**
 * Takes a payment through its saga (DOMAIN.md §7, ADR-0020).
 *
 * <p>Each step does one thing outside the database (ask the ledger or the PSP) and then saves the
 * result. No database transaction is open while it waits for an answer. A crash between the two
 * leaves the payment in the old state, and the step is done again. That is safe because the ledger
 * and the PSP recognise a repeated request.
 *
 * <p>So it is also harmless if two threads work on the same payment. They ask the same questions
 * and get the same answers, and only the first one's result is saved.
 */
public final class PaymentSaga {

    private final PaymentChanges changes;
    private final Ledger ledger;
    private final PspGateway psp;
    private final RiskCheck risk;
    private final RandomGenerator random;
    private final SagaOptions options;

    public PaymentSaga(
            PaymentChanges changes,
            Ledger ledger,
            PspGateway psp,
            RiskCheck risk,
            RandomGenerator random,
            SagaOptions options) {
        this.changes = changes;
        this.ledger = ledger;
        this.psp = psp;
        this.risk = risk;
        this.random = random;
        this.options = options;
    }

    /** What a step led to, and whether the next one can follow right away. */
    private record Step(Payment payment, boolean goOn) {}

    /** Goes on until the payment is finished or has to wait for something. The caller holds its lease. */
    public Payment run(Payment claimed) {
        Step step = new Step(claimed, true);
        while (step.goOn()) {
            step = next(step.payment());
        }
        return step.payment();
    }

    /** When the lease of a payment taken now runs out. */
    Instant leaseEnd() {
        return changes.now().plus(options.lease());
    }

    private Step next(Payment payment) {
        try {
            return switch (payment.state()) {
                case INITIATED -> start(payment);
                case FUNDS_HELD -> submit(payment);
                case PENDING_PSP -> waitedTooLong(payment) ? giveUp(payment) : submit(payment);
                // Only a crash leaves a payment here: we saved that we would send it, and never
                // saved an answer. The PSP may have it.
                case PSP_SUBMITTED ->
                    move(payment, current -> current.unknown("the answer was lost in a crash", changes.now()));
                case PSP_UNKNOWN -> ask(payment);
                case PSP_CONFIRMED -> post(payment);
                case POSTED -> move(payment, current -> current.completed(changes.now()));
                case COMPENSATING -> release(payment);
                case COMPLETED, COMPENSATED, FAILED -> new Step(payment, false);
            };
        } catch (Ledger.Unavailable e) {
            Duration pause = options.retry().pause(payment.attempts(), random);
            return wait(payment, current -> current.retryAt(changes.now().plus(pause)));
        }
    }

    private Step start(Payment payment) {
        PaymentTerms terms = payment.terms();
        if (!payment.cleared()) {
            Optional<String> objection = objection(terms);
            if (objection.isPresent()) {
                // Unless another worker's checks passed in the meantime: it may have made the hold.
                return move(
                        payment,
                        current -> current.cleared()
                                ? current
                                : current.failed(objection.get(), "refused before anything was held", changes.now()));
            }
            // Saved on its own. If the checks ran again after the hold was made and said no this
            // time, the payment would fail and nobody would ever release the hold.
            Step cleared = move(payment, Payment::checksPassed);
            if (!cleared.goOn()) {
                return cleared;
            }
        }
        if (!terms.holdsFunds()) {
            return submit(payment);
        }
        try {
            var hold = ledger.hold(
                    terms.tenant(),
                    key(terms.id(), "hold"),
                    terms.payer(),
                    terms.amount(),
                    terms.id().toString());
            return move(payment, current -> current.fundsHeld(hold, changes.now()));
        } catch (Ledger.Refused e) {
            return fail(payment, code(e), "the ledger didn't hold the funds");
        }
    }

    /** Why the payment can't go ahead; empty if it can. */
    private Optional<String> objection(PaymentTerms terms) {
        try {
            if (terms.payer() != null) {
                Ledger.AccountInfo payer = ledger.account(terms.tenant(), terms.payer());
                if (!terms.type().allowsPayer(payer.kind())) {
                    return Optional.of("PAYER_NOT_ALLOWED");
                }
                if (!payer.currency().equals(terms.amount().currency())) {
                    return Optional.of("CURRENCY_MISMATCH");
                }
            }
            if (terms.payee() != null) {
                Ledger.AccountInfo payee = ledger.account(terms.tenant(), terms.payee());
                if (!terms.type().allowsPayee(payee.kind())) {
                    return Optional.of("PAYEE_NOT_ALLOWED");
                }
                if (!payee.currency().equals(terms.amount().currency())) {
                    return Optional.of("CURRENCY_MISMATCH");
                }
            }
        } catch (Ledger.Refused e) {
            return Optional.of(code(e));
        }
        return risk.allows(terms) ? Optional.empty() : Optional.of("RISK_DECLINED");
    }

    private Step submit(Payment payment) {
        Optional<PspGateway.Submission> permission = psp.prepare();
        if (permission.isEmpty()) {
            return queue(payment, "the PSP isn't taking calls");
        }
        try (PspGateway.Submission submission = permission.get()) {
            Instant validUntil = changes.now().plus(options.pspValidity());
            Step submitted = move(payment, current -> current.submitted(validUntil, changes.now()));
            if (!submitted.goOn()) {
                return submitted;
            }
            PspAnswer answer = submission.send(payment.terms(), validUntil);
            return switch (answer) {
                case PspAnswer.Definite definite -> {
                    Payment settled = changes.settle(payment.id(), definite, "the PSP's answer", leaseEnd());
                    yield settled.state() == PaymentState.PSP_SUBMITTED
                            ? unknown(settled, "the PSP's answer doesn't fit the payment")
                            : new Step(settled, true);
                }
                case PspAnswer.NeverSent(var why) -> queue(submitted.payment(), "never reached the PSP: " + why);
                case PspAnswer.Processing _ -> unknown(submitted.payment(), "the PSP is still working on it");
                case PspAnswer.NoAnswer(var why) -> unknown(submitted.payment(), "no definite answer: " + why);
                case PspAnswer.NotFound _ ->
                    unknown(submitted.payment(), "the PSP doesn't know the payment it was sent");
            };
        }
    }

    private Step queue(Payment payment, String why) {
        // A pause, because the breaker may still be closed: it takes several failures to open it.
        Duration pause = options.retry().pause(0, random);
        return wait(payment, current -> {
            Payment queued = current.state() == PaymentState.PENDING_PSP ? current : current.queued(why, changes.now());
            return queued.leasedUntil(changes.now().plus(pause));
        });
    }

    private Step unknown(Payment payment, String why) {
        Duration pause = options.polling().pause(0, random);
        return wait(
                payment,
                current -> current.unknown(why, changes.now())
                        .leasedUntil(changes.now().plus(pause)));
    }

    private Step ask(Payment payment) {
        if (payment.escalatedAt() != null) {
            return new Step(payment, false);
        }
        return inquire(payment) instanceof PspAnswer.Definite definite
                ? decided(payment, definite)
                : askAgainLater(payment);
    }

    /** Asks the PSP what became of a payment. "Never heard of it" is a no once it is too late to execute it. */
    PspAnswer inquire(Payment payment) {
        Instant asked = changes.now();
        PspAnswer answer = psp.status(payment.terms());
        return answer instanceof PspAnswer.NotFound && payment.pspCanNoLongerExecute(asked, options.pspClockMargin())
                ? new PspAnswer.Declined(PaymentOutcome.NEVER_REACHED_THE_PSP)
                : answer;
    }

    private Step decided(Payment payment, PspAnswer.Definite answer) {
        Payment settled = changes.settle(payment.id(), answer, "a status check", leaseEnd());
        // Still unknown means that the answer doesn't fit. A person has to look at it.
        return settled.state() == PaymentState.PSP_UNKNOWN ? askAgainLater(settled) : new Step(settled, true);
    }

    private Step askAgainLater(Payment payment) {
        Instant now = changes.now();
        if (!now.isBefore(payment.stateSince().plus(options.pollingBudget()))) {
            return wait(payment, current -> current.escalated(now));
        }
        Duration pause = options.polling().pause(payment.attempts() + 1, random);
        return wait(payment, current -> current.retryAt(now.plus(pause)));
    }

    private Step post(Payment payment) {
        PaymentTerms terms = payment.terms();
        try {
            Posting posting = Posting.of(
                    terms,
                    type -> ledger.systemAccount(
                            terms.tenant(), type, terms.amount().currency()));
            var transaction = payment.holdId() == null
                    ? ledger.post(terms.tenant(), key(terms.id(), "post"), posting)
                    : ledger.capture(terms.tenant(), key(terms.id(), "capture"), payment.holdId(), posting);
            return move(payment, current -> current.posted(transaction, changes.now()));
        } catch (Ledger.Refused e) {
            return park(payment, "the PSP executed the payment, but the ledger won't post it: " + e.getMessage());
        }
    }

    private Step release(Payment payment) {
        try {
            ledger.voidHold(payment.tenant(), key(payment.id(), "void"), payment.holdId());
            return move(payment, current -> current.compensated(changes.now()));
        } catch (Ledger.Refused e) {
            return park(payment, "the ledger won't release the hold: " + e.getMessage());
        }
    }

    private boolean waitedTooLong(Payment payment) {
        return !changes.now().isBefore(payment.terms().createdAt().plus(options.queueLimit()));
    }

    /** Safe, because a queued payment never reached the PSP. */
    private Step giveUp(Payment payment) {
        return fail(payment, PaymentOutcome.PSP_UNAVAILABLE, "waited too long for the PSP");
    }

    private Step fail(Payment payment, String code, String why) {
        return move(payment, current -> current.failed(code, why, changes.now()));
    }

    /** Leaves the payment to a person. */
    private Step park(Payment payment, String detail) {
        changes.open(Incident.about(payment, Incident.Kind.LEDGER_REFUSED, detail));
        return wait(payment, Payment::parked);
    }

    /** Saves a step and goes on, still holding the lease. */
    private Step move(Payment from, UnaryOperator<Payment> change) {
        return save(
                from,
                current -> {
                    Payment moved = change.apply(current);
                    return moved.state().isFinal() ? moved : moved.leasedUntil(leaseEnd());
                },
                true);
    }

    /** Saves a change and leaves the payment alone until it is due again. */
    private Step wait(Payment from, UnaryOperator<Payment> change) {
        return save(from, change, false);
    }

    private Step save(Payment from, UnaryOperator<Payment> change, boolean goOn) {
        boolean[] ours = {false};
        Payment saved = changes.change(from.id(), current -> {
            // Not in that state any more: a webhook or another thread was faster, and goes on from there.
            ours[0] = current.state() == from.state();
            return ours[0] ? change.apply(current) : current;
        });
        return new Step(saved, goOn && ours[0]);
    }

    private static IdempotencyKey key(PaymentId payment, String step) {
        return new IdempotencyKey("payment:" + payment + ":" + step);
    }

    private static String code(Ledger.Refused refusal) {
        return refusal.code().replace('-', '_').toUpperCase(Locale.ROOT);
    }
}
