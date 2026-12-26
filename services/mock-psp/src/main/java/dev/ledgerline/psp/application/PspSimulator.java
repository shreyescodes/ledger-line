package dev.ledgerline.psp.application;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.psp.domain.Behaviour;
import dev.ledgerline.psp.domain.Behaviour.Fault;
import dev.ledgerline.psp.domain.Chargeback;
import dev.ledgerline.psp.domain.PaymentKind;
import dev.ledgerline.psp.domain.PaymentOrder;
import dev.ledgerline.psp.domain.PaymentStatus;
import dev.ledgerline.psp.domain.PspEvent;
import dev.ledgerline.psp.domain.PspPayment;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.random.RandomGenerator;

/**
 * The PSP. However badly it behaves towards its client, its own records stay right: a payment id is
 * executed at most once, a result never changes, and nothing is executed after its deadline.
 */
public final class PspSimulator {

    private static final String DECLINED = "DECLINED_BY_BANK";
    private static final String EXPIRED = "EXPIRED";

    private final ConcurrentMap<UUID, PspPayment> payments = new ConcurrentHashMap<>();
    private final ConcurrentMap<UUID, Chargeback> chargebacks = new ConcurrentHashMap<>();
    private final Webhooks webhooks;
    private final Later later;
    private final IdGenerator ids;
    private final Clock clock;
    private final RandomGenerator random;
    private final long disputeFee;
    private volatile Setting setting = new Setting(Behaviour.NORMAL);

    /**
     * Starts with no payments and normal behaviour.
     *
     * @param disputeFee what a chargeback costs the tenant on top, in minor units
     */
    public PspSimulator(
            Webhooks webhooks, Later later, IdGenerator ids, Clock clock, RandomGenerator random, long disputeFee) {
        this.webhooks = webhooks;
        this.later = later;
        this.ids = ids;
        this.clock = clock;
        this.random = random;
        this.disputeFee = disputeFee;
    }

    public Behaviour behaviour() {
        return setting.behaviour;
    }

    /** Applies to requests from now on. Payments that are PROCESSING keep the outcome they started with. */
    public void behave(Behaviour behaviour) {
        setting = new Setting(behaviour);
    }

    /** Executes a payment, or repeats its result if it was executed before. */
    public Reply submit(PaymentOrder order) throws InterruptedException {
        Setting now = setting;
        Thread.sleep(now.behaviour.latency());
        Fault fault = now.nextFault(random);
        if (!fault.executes()) {
            return failure(fault);
        }
        PspPayment payment = execute(order, now.behaviour);
        if (!payment.order().sameAs(order)) {
            return new Reply.Conflict();
        }
        return fault == Fault.NONE ? new Reply.Answer(payment) : failure(fault);
    }

    public Reply status(UUID paymentId) {
        Fault fault = setting.behaviour.statusFault();
        if (fault != Fault.NONE) {
            return failure(fault);
        }
        PspPayment payment = payments.get(paymentId);
        return payment == null ? new Reply.NotFound() : new Reply.Answer(payment);
    }

    /**
     * Has the payer's bank take a payment back.
     *
     * @throws IllegalArgumentException if there is nothing to take back
     */
    public Chargeback chargeBack(UUID paymentId) {
        PspPayment payment = payments.get(paymentId);
        if (payment == null
                || payment.status() != PaymentStatus.SUCCEEDED
                || payment.order().kind() != PaymentKind.PAY_IN) {
            throw new IllegalArgumentException("only a successful pay-in can be charged back");
        }
        Behaviour behaviour = setting.behaviour;
        Money amount = payment.order().amount();
        Money fee = Money.of(disputeFee, amount.currency());
        Chargeback fresh = new Chargeback(ids.next(), paymentId, payment.pspRef(), amount, fee, clock.instant());
        Chargeback chargeback = chargebacks.computeIfAbsent(paymentId, id -> fresh);
        PspEvent event = new PspEvent.ChargedBack(ids.next(), chargeback.at(), chargeback);
        switch (behaviour.webhooks()) {
            case LOST -> {}
            case DUPLICATED -> {
                webhooks.send(event, behaviour.webhookDelay());
                webhooks.send(event, behaviour.webhookDelay());
            }
            case DELIVERED, OUT_OF_ORDER, CONTRADICTORY -> webhooks.send(event, behaviour.webhookDelay());
        }
        return chargeback;
    }

    /** Everything the PSP has on record, oldest first. This is what really happened. */
    public List<PspPayment> payments() {
        return payments.values().stream()
                .sorted(Comparator.comparing(PspPayment::createdAt).thenComparing(PspPayment::pspRef))
                .toList();
    }

    /** Every chargeback, oldest first. */
    public List<Chargeback> chargebacks() {
        return chargebacks.values().stream()
                .sorted(Comparator.comparing(Chargeback::at).thenComparing(Chargeback::id))
                .toList();
    }

    private PspPayment execute(PaymentOrder order, Behaviour behaviour) {
        UUID ref = ids.next();
        // Atomic per id, so of several simultaneous requests exactly one executes the payment.
        PspPayment payment = payments.computeIfAbsent(order.paymentId(), id -> begin(order, ref, behaviour));
        if (payment.pspRef().equals(pspRef(ref))) {
            if (payment.status() == PaymentStatus.PROCESSING) {
                later.run(behaviour.processingTime(), () -> finish(order.paymentId(), behaviour));
            } else {
                announce(payment, behaviour);
            }
        }
        return payment;
    }

    private PspPayment begin(PaymentOrder order, UUID ref, Behaviour behaviour) {
        Instant now = clock.instant();
        PspPayment payment = new PspPayment(order, pspRef(ref), PaymentStatus.PROCESSING, null, now, now);
        if (now.isAfter(order.validUntil())) {
            return payment.finish(PaymentStatus.DECLINED, EXPIRED, now);
        }
        return behaviour.outcome().startsProcessing()
                ? payment
                : payment.finish(behaviour.outcome().result(), reason(behaviour), now);
    }

    private void finish(UUID paymentId, Behaviour behaviour) {
        PspPayment finished = payments.computeIfPresent(
                paymentId,
                (id, payment) -> payment.finish(behaviour.outcome().result(), reason(behaviour), clock.instant()));
        announce(finished, behaviour);
    }

    private void announce(PspPayment payment, Behaviour behaviour) {
        PspEvent result = event(payment, payment.status(), payment.reason());
        Duration delay = behaviour.webhookDelay();
        // Far enough apart to arrive one after the other.
        Duration afterwards = delay.plusMillis(200);
        switch (behaviour.webhooks()) {
            case DELIVERED -> webhooks.send(result, delay);
            case LOST -> {}
            case DUPLICATED -> {
                webhooks.send(result, delay);
                webhooks.send(result, delay);
            }
            case OUT_OF_ORDER -> {
                webhooks.send(result, delay);
                webhooks.send(event(payment, PaymentStatus.PROCESSING, null), afterwards);
            }
            case CONTRADICTORY -> {
                boolean succeeded = payment.status() == PaymentStatus.SUCCEEDED;
                webhooks.send(result, delay);
                webhooks.send(
                        event(
                                payment,
                                succeeded ? PaymentStatus.DECLINED : PaymentStatus.SUCCEEDED,
                                succeeded ? DECLINED : null),
                        afterwards);
            }
        }
    }

    private PspEvent event(PspPayment payment, PaymentStatus status, String reason) {
        Instant at = status == PaymentStatus.PROCESSING ? payment.createdAt() : payment.updatedAt();
        return new PspEvent.PaymentChanged(ids.next(), at, payment, status, reason);
    }

    private static Reply failure(Fault fault) {
        return switch (fault) {
            case TIMEOUT_BEFORE, TIMEOUT_AFTER -> new Reply.Silence();
            case ERROR_BEFORE -> new Reply.ServerError(503);
            case ERROR_AFTER -> new Reply.ServerError(500);
            case DROP_AFTER -> new Reply.BrokenConnection();
            case NONE -> throw new IllegalArgumentException("nothing went wrong");
        };
    }

    private static String reason(Behaviour behaviour) {
        return behaviour.outcome().result() == PaymentStatus.DECLINED ? DECLINED : null;
    }

    static String pspRef(UUID ref) {
        return "psp_" + ref.toString().replace("-", "");
    }

    /** A behaviour, and how many more requests its fault may hit. */
    private static final class Setting {

        private final Behaviour behaviour;
        private final AtomicInteger faultsLeft;

        Setting(Behaviour behaviour) {
            this.behaviour = behaviour;
            this.faultsLeft =
                    new AtomicInteger(behaviour.faultTimes() == null ? Integer.MAX_VALUE : behaviour.faultTimes());
        }

        Fault nextFault(RandomGenerator random) {
            if (behaviour.fault() == Fault.NONE || random.nextInt(100) >= behaviour.faultPercent()) {
                return Fault.NONE;
            }
            return faultsLeft.getAndUpdate(left -> Math.max(0, left - 1)) > 0 ? behaviour.fault() : Fault.NONE;
        }
    }
}
