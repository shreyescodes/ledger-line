package dev.ledgerline.payment.application;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.PaymentStore.Returned;
import dev.ledgerline.payment.application.PaymentStore.Transition;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentException;
import dev.ledgerline.payment.domain.PaymentException.InvalidPayment;
import dev.ledgerline.payment.domain.PaymentException.NotRefundable;
import dev.ledgerline.payment.domain.PaymentException.RefundTooLarge;
import dev.ledgerline.payment.domain.PaymentException.UnknownPayment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PaymentType;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.payment.domain.Vpa;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** What clients can do with payments. */
public final class PaymentService {

    private final Transactions transactions;
    private final PaymentStore payments;
    private final AddressService addresses;
    private final RequestStore requests;
    private final PaymentDispatcher dispatcher;
    private final PaymentSaga saga;
    private final PaymentChanges changes;
    private final PaymentWatch watch;
    private final AuditTrail audit;
    private final IdGenerator ids;
    private final int feeBasisPoints;

    /**
     * Starts nothing by itself.
     *
     * @param feeBasisPoints what a merchant pays on a payment
     */
    public PaymentService(
            Transactions transactions,
            PaymentStore payments,
            AddressService addresses,
            RequestStore requests,
            PaymentDispatcher dispatcher,
            PaymentSaga saga,
            PaymentChanges changes,
            PaymentWatch watch,
            AuditTrail audit,
            IdGenerator ids,
            int feeBasisPoints) {
        this.transactions = transactions;
        this.payments = payments;
        this.addresses = addresses;
        this.requests = requests;
        this.dispatcher = dispatcher;
        this.saga = saga;
        this.changes = changes;
        this.watch = watch;
        this.audit = audit;
        this.ids = ids;
        this.feeBasisPoints = feeBasisPoints;
    }

    /**
     * What a client asks for.
     *
     * @param payer null if the money comes from outside
     * @param payee null if it goes outside, or to an address
     * @param payeeAddress where it goes, instead of {@code payee}; null if that isn't an address
     */
    public record NewPayment(
            PaymentType type, UUID payer, UUID payee, Vpa payeeAddress, Money amount, String reference) {}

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

    /**
     * A tenant's recent payments. The caller requests one extra row to detect another page.
     *
     * @param status null for all
     */
    public List<Payment> recent(TenantId tenant, PaymentState status, PaymentId before, int limit) {
        return transactions.inTransaction(() -> payments.recent(tenant, status, before, limit));
    }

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
        return pay(tenant, key, fingerprint, responses, _ -> request, _ -> {});
    }

    /**
     * Creates a payment together with another change.
     *
     * @param request decides what to pay, at the time it is given. It runs in the payment's
     *     transaction, so it can lock what the decision depends on, or refuse.
     * @param alongside saves the other change in the same transaction, once the payment is saved
     */
    Reply pay(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Responses responses,
            Function<Instant, NewPayment> request,
            Consumer<Payment> alongside) {
        return handle(tenant, key, fingerprint, responses, () -> terms(tenant, request), alongside);
    }

    private PaymentTerms terms(TenantId tenant, Function<Instant, NewPayment> request) {
        Instant now = changes.now();
        NewPayment wanted = request.apply(now);
        return PaymentTerms.of(
                new PaymentId(ids.next()),
                tenant,
                wanted.type(),
                wanted.payer(),
                payee(tenant, wanted),
                wanted.amount(),
                wanted.reference(),
                feeBasisPoints,
                now);
    }

    /** Looked up in the payment's own transaction, so a retry doesn't depend on what the address does later. */
    private UUID payee(TenantId tenant, NewPayment request) {
        if (request.payeeAddress() == null) {
            return request.payee();
        }
        if (request.payee() != null) {
            throw new InvalidPayment("a payment goes to an account or to an address, not to both");
        }
        return addresses.resolve(tenant, request.payeeAddress()).account();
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
        return handle(
                tenant,
                key,
                fingerprint,
                responses,
                () -> {
                    // Refunds of one payment take turns here. Otherwise two could both fit under the cap
                    // on their own and exceed it together (invariant I16).
                    Payment original = payments.lock(id)
                            .filter(payment -> payment.tenant().equals(tenant))
                            .orElseThrow(() -> new UnknownPayment(id));
                    requireRefundable(original, amount);
                    return original.terms().refund(new PaymentId(ids.next()), amount, reference, changes.now());
                },
                _ -> {});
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
            Supplier<PaymentTerms> terms,
            Consumer<Payment> alongside) {
        Begun begun = transactions.inTransaction(() -> begin(tenant, key, fingerprint, responses, terms, alongside));
        if (begun.response() != null) {
            return new Reply(begun.response(), begun.replayed());
        }
        Future<?> running = begun.created() == null ? null : dispatcher.start(begun.created());
        Payment payment = watch.follow(begun.payment(), running);
        return new Reply(requests.complete(tenant, key, responses.of(payment)), begun.replayed());
    }

    private Begun begin(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            Responses responses,
            Supplier<PaymentTerms> terms,
            Consumer<Payment> alongside) {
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
            audit.changed("payment " + payment.id());
            requests.insert(tenant, key, fingerprint, payment.id(), null, changes.now());
            alongside.accept(payment);
            return new Begun(payment, payment.id(), null, false);
        } catch (PaymentException refusal) {
            // An answer like any other. A refund that is refused now mustn't succeed on a retry
            // because another one failed in the meantime: the client may have given up on it.
            StoredResponse response = responses.of(refusal);
            requests.insert(tenant, key, fingerprint, null, response, changes.now());
            return new Begun(null, null, response, false);
        }
    }
}
