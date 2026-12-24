package dev.ledgerline.payment.application;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.PaymentStore.Returned;
import dev.ledgerline.payment.application.PaymentStore.Transition;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentException;
import dev.ledgerline.payment.domain.PaymentException.NotRefundable;
import dev.ledgerline.payment.domain.PaymentException.RefundTooLarge;
import dev.ledgerline.payment.domain.PaymentException.UnknownPayment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PaymentType;
import dev.ledgerline.payment.domain.TenantId;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/** What clients can do with payments. */
public final class PaymentService {

    private static final long LOOK_AGAIN_MILLIS = 25;

    private final Transactions transactions;
    private final PaymentStore payments;
    private final RequestStore requests;
    private final PaymentDispatcher dispatcher;
    private final PaymentSaga saga;
    private final PaymentChanges changes;
    private final IdGenerator ids;
    private final Options options;

    /**
     * Settings.
     *
     * @param feeBasisPoints what a merchant pays on a payment
     * @param patience how long a request waits for its payment before it answers "in progress"
     */
    public record Options(int feeBasisPoints, Duration patience) {}

    public PaymentService(
            Transactions transactions,
            PaymentStore payments,
            RequestStore requests,
            PaymentDispatcher dispatcher,
            PaymentSaga saga,
            PaymentChanges changes,
            IdGenerator ids,
            Options options) {
        this.transactions = transactions;
        this.payments = payments;
        this.requests = requests;
        this.dispatcher = dispatcher;
        this.saga = saga;
        this.changes = changes;
        this.ids = ids;
        this.options = options;
    }

    /**
     * What a client asks for.
     *
     * @param payer null if the money comes from outside
     * @param payee null if it goes outside
     */
    public record NewPayment(PaymentType type, UUID payer, UUID payee, Money amount, String reference) {}

    /** Turns results into HTTP responses. Belongs to the web layer; the text is stored here. */
    public interface Responses {

        StoredResponse of(Payment payment);

        StoredResponse of(PaymentException refusal);
    }

    /**
     * An answer to a request.
     *
     * @param replayed whether an earlier request with the same key got it first
     */
    public record Reply(StoredResponse response, boolean replayed) {}

    /** A payment with its history. */
    public record View(Payment payment, List<Transition> history, Returned returned) {}

    public View view(TenantId tenant, PaymentId id) {
        return transactions.inTransaction(() -> {
            Payment payment = payments.find(tenant, id).orElseThrow(() -> new UnknownPayment(id));
            return new View(payment, payments.history(id), payments.returned(payment));
        });
    }

    public Reply create(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            NewPayment request,
            Responses responses) {
        return handle(
                tenant,
                key,
                fingerprint,
                responses,
                () -> PaymentTerms.of(
                        new PaymentId(ids.next()),
                        tenant,
                        request.type(),
                        request.payer(),
                        request.payee(),
                        request.amount(),
                        request.reference(),
                        options.feeBasisPoints(),
                        changes.now()));
    }

    /** Gives back all or part of a merchant payment. */
    public Reply refund(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            PaymentId id,
            Money amount,
            String reference,
            Responses responses) {
        return handle(tenant, key, fingerprint, responses, () -> {
            // Refunds of one payment take turns here. Otherwise two could both fit under the cap
            // on their own and exceed it together (invariant I16).
            Payment original = payments.lock(id)
                    .filter(payment -> payment.tenant().equals(tenant))
                    .orElseThrow(() -> new UnknownPayment(id));
            requireRefundable(original, amount);
            return original.terms().refund(new PaymentId(ids.next()), amount, reference, changes.now());
        });
    }

    private void requireRefundable(Payment original, Money amount) {
        PaymentTerms terms = original.terms();
        if (terms.type() != PaymentType.PAYMENT) {
            throw new NotRefundable("only a payment to a merchant can be refunded, not a " + terms.type());
        }
        if (original.state() != PaymentState.COMPLETED) {
            throw new NotRefundable("the payment is " + original.state() + ", not COMPLETED");
        }
        if (!amount.currency().equals(terms.amount().currency())) {
            throw new NotRefundable("the payment was in " + terms.amount().currency());
        }
        long left = terms.amount().amount() - payments.returned(original).total();
        if (amount.amount() > left) {
            throw new RefundTooLarge("only " + Money.of(Math.max(0, left), amount.currency()) + " of the payment of "
                    + terms.amount() + " can still be refunded");
        }
    }

    /**
     * What the first transaction of a request found or did.
     *
     * @param created the payment, if this request made it
     * @param response the answer, if there is one already
     * @param replayed whether an earlier request had the same key
     */
    private record Begun(Payment created, PaymentId payment, StoredResponse response, boolean replayed) {}

    private Reply handle(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Responses responses,
            Supplier<PaymentTerms> terms) {
        Begun begun = transactions.inTransaction(() -> begin(tenant, key, fingerprint, responses, terms));
        if (begun.response() != null) {
            return new Reply(begun.response(), begun.replayed());
        }
        Future<?> running = begun.created() == null ? null : dispatcher.start(begun.created());
        Payment payment = waitFor(begun.payment(), running);
        return new Reply(requests.complete(tenant, key, responses.of(payment)), begun.replayed());
    }

    private Begun begin(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Responses responses,
            Supplier<PaymentTerms> terms) {
        Optional<RequestStore.Earlier> earlier = requests.begin(tenant, key);
        if (earlier.isPresent()) {
            if (!earlier.get().fingerprint().equals(fingerprint)) {
                throw new KeyReusedException(key);
            }
            return new Begun(null, earlier.get().payment(), earlier.get().response(), true);
        }
        try {
            Payment payment = Payment.initiated(terms.get()).leasedUntil(saga.leaseEnd());
            payments.insert(payment);
            requests.insert(tenant, key, fingerprint, payment.id(), null, changes.now());
            return new Begun(payment, payment.id(), null, false);
        } catch (PaymentException refusal) {
            // An answer like any other. A refund that is refused now mustn't succeed on a retry
            // because another one failed in the meantime: the client may have given up on it.
            StoredResponse response = responses.of(refusal);
            requests.insert(tenant, key, fingerprint, null, response, changes.now());
            return new Begun(null, null, response, false);
        }
    }

    /** Waits a little for the payment to finish, or to get stuck waiting for the PSP. */
    private Payment waitFor(PaymentId id, Future<?> running) {
        long deadline = System.nanoTime() + options.patience().toNanos();
        try {
            if (running != null) {
                running.get(options.patience().toMillis(), TimeUnit.MILLISECONDS);
            }
            Payment payment = current(id);
            while (!settled(payment) && System.nanoTime() < deadline) {
                Thread.sleep(LOOK_AGAIN_MILLIS);
                payment = current(id);
            }
            return payment;
        } catch (TimeoutException _) {
            return current(id);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return current(id);
        } catch (ExecutionException e) {
            throw new IllegalStateException("the dispatcher handles every failure itself", e);
        }
    }

    private static boolean settled(Payment payment) {
        return payment.state().isFinal()
                || payment.state() == PaymentState.PENDING_PSP
                || payment.state() == PaymentState.PSP_UNKNOWN;
    }

    private Payment current(PaymentId id) {
        return payments.find(id).orElseThrow(() -> new IllegalStateException("payment " + id + " disappeared"));
    }
}
