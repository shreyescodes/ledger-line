package dev.ledgerline.payment.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.payment.domain.Chargeback;
import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentType;
import dev.ledgerline.payment.domain.Posting;
import dev.ledgerline.payment.domain.SystemAccount;
import java.time.Instant;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Posts chargebacks to the ledger. Like a payment's steps, it can be repeated at any point: both
 * postings have fixed idempotency keys, and the chargeback stays due until both are done.
 */
public final class ChargebackProcessor {

    private static final Logger LOG = LoggerFactory.getLogger(ChargebackProcessor.class);
    private static final int BATCH = 20;

    private final Transactions transactions;
    private final ChargebackStore chargebacks;
    private final PaymentStore payments;
    private final Ledger ledger;
    private final PaymentChanges changes;
    private final RandomGenerator random;
    private final SagaOptions options;
    private final Traces traces;

    public ChargebackProcessor(
            Transactions transactions,
            ChargebackStore chargebacks,
            PaymentStore payments,
            Ledger ledger,
            PaymentChanges changes,
            RandomGenerator random,
            SagaOptions options,
            Traces traces) {
        this.transactions = transactions;
        this.chargebacks = chargebacks;
        this.payments = payments;
        this.ledger = ledger;
        this.changes = changes;
        this.random = random;
        this.options = options;
        this.traces = traces;
    }

    /** Posts the chargebacks that are due. */
    public void runDue() {
        Instant now = changes.now();
        for (Chargeback chargeback : chargebacks.claimDue(now, now.plus(options.lease()), BATCH)) {
            PaymentScope.run(
                    chargeback.tenant(),
                    chargeback.payment(),
                    () -> traces.run(null, "chargeback.step", () -> tryToPost(chargeback)));
        }
    }

    private void tryToPost(Chargeback chargeback) {
        try {
            post(chargeback);
        } catch (Ledger.Unavailable e) {
            later(chargeback);
        } catch (RuntimeException e) {
            LOG.error("Chargeback {} got stuck, it is retried later", chargeback.id(), e);
        }
    }

    private void post(Chargeback chargeback) {
        Payment payment =
                payments.find(chargeback.tenant(), chargeback.payment()).orElseThrow();
        if (!payment.state().isFinal()) {
            // The PSP can be faster than we are. First the payment, then its reversal.
            later(chargeback);
            return;
        }
        if (payment.state() != PaymentState.COMPLETED) {
            review(chargeback, payment, "the payment never happened: it is " + payment.state());
            return;
        }
        if (payment.terms().type() != PaymentType.PAYMENT || payment.terms().payer() != null) {
            // A wallet can't go below zero, so somebody has to decide who bears the loss.
            review(chargeback, payment, "only merchant payments from outside are charged back automatically");
            return;
        }
        try {
            UUID merchant = payment.terms().payee();
            UUID clearing = ledger.systemAccount(
                    chargeback.tenant(),
                    SystemAccount.PSP_CLEARING,
                    chargeback.amount().currency());
            ledger.post(
                    chargeback.tenant(), key(chargeback, "post"), Posting.chargeback(chargeback, merchant, clearing));
            if (chargeback.fee().isPositive()) {
                ledger.post(
                        chargeback.tenant(),
                        key(chargeback, "fee"),
                        Posting.disputeFee(chargeback, merchant, clearing));
            }
        } catch (Ledger.Refused e) {
            review(chargeback, payment, "the ledger refused it: " + e.getMessage());
            return;
        }
        save(chargeback.finished(Chargeback.State.POSTED));
    }

    private void review(Chargeback chargeback, Payment payment, String why) {
        transactions.inTransaction(() -> {
            chargebacks.save(chargeback.finished(Chargeback.State.NEEDS_REVIEW));
            changes.open(Incident.about(
                    payment,
                    Incident.Kind.CHARGEBACK_NOT_POSTED,
                    "chargeback %s of %s: %s".formatted(chargeback.id(), chargeback.amount(), why)));
            return null;
        });
    }

    private void later(Chargeback chargeback) {
        save(chargeback.retryAt(changes.now().plus(options.retry().pause(chargeback.attempts(), random))));
    }

    private void save(Chargeback chargeback) {
        transactions.inTransaction(() -> {
            chargebacks.save(chargeback);
            return null;
        });
    }

    private static IdempotencyKey key(Chargeback chargeback, String step) {
        return new IdempotencyKey("chargeback:" + chargeback.id() + ":" + step);
    }
}
