package dev.ledgerline.payment.application;

import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.payment.application.PaymentStore.Claimed;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.function.IntFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decides who works on which payment, and when. Several instances of the service can do this at the
 * same time: a payment is claimed in the database first.
 */
public final class PaymentDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentDispatcher.class);
    private static final String STEP = "payment.step";

    private final PaymentStore payments;
    private final PaymentSaga saga;
    private final PaymentChanges changes;
    private final PspGateway psp;
    private final ExecutorService workers;
    private final SagaOptions options;
    private final Traces traces;
    /** Limits background work only. Payments that a client is waiting for never queue here. */
    private final Semaphore slots;

    /**
     * Starts nothing by itself.
     *
     * @param background how many payments may be worked on in the background at once
     */
    public PaymentDispatcher(
            PaymentStore payments,
            PaymentSaga saga,
            PaymentChanges changes,
            PspGateway psp,
            ExecutorService workers,
            SagaOptions options,
            Traces traces,
            int background) {
        this.payments = payments;
        this.saga = saga;
        this.changes = changes;
        this.psp = psp;
        this.workers = workers;
        this.options = options;
        this.traces = traces;
        this.slots = new Semaphore(background);
    }

    /** Works on a new payment whose lease the caller already holds, as part of the caller's trace. */
    public Future<?> start(Payment created) {
        Claimed claimed = new Claimed(created, traces.current());
        return workers.submit(() -> run(claimed));
    }

    /** Works on a payment now if it is due and nobody else has it. */
    public void wake(TenantId tenant, PaymentId id) {
        var _ = workers.submit(() -> PaymentScope.run(tenant, id, () -> {
            try {
                payments.claim(id, changes.now(), saga.leaseEnd()).ifPresent(this::run);
            } catch (RuntimeException e) {
                LOG.warn("Couldn't take payment {}; it stays due", id, e);
            }
        }));
    }

    /** Takes up payments whose time has come: retries, status checks, and what a crash left behind. */
    public void runDue() {
        runAll(free -> payments.claimDue(changes.now(), saga.leaseEnd(), free));
        Instant cutoff = changes.now().minus(options.queueLimit());
        runAll(free -> payments.claimExpired(changes.now(), cutoff, saga.leaseEnd(), free));
    }

    /** Takes up queued payments, as many as the PSP can take now. */
    public void runQueue() {
        int capacity = psp.capacity();
        if (capacity > 0) {
            runAll(free -> payments.claimQueued(changes.now(), saga.leaseEnd(), Math.min(free, capacity)));
        }
    }

    private void runAll(IntFunction<List<Claimed>> claim) {
        int free = slots.drainPermits();
        int used = 0;
        try {
            if (free == 0) {
                return;
            }
            for (Claimed claimed : claim.apply(free)) {
                var _ = workers.submit(() -> {
                    try {
                        run(claimed);
                    } finally {
                        slots.release();
                    }
                });
                used++;
            }
        } finally {
            slots.release(free - used);
        }
    }

    /**
     * Every payment is worked on in its own tenant's scope and in its own trace, whichever thread or
     * claim it came from.
     */
    private void run(Claimed claimed) {
        Payment payment = claimed.payment();
        PaymentScope.run(payment.tenant(), payment.id(), () -> {
            try {
                traces.run(claimed.trace(), STEP, () -> {
                    var _ = saga.run(payment);
                });
            } catch (RuntimeException e) {
                // Nothing is lost: the lease runs out and somebody takes it up again.
                LOG.error("Payment {} got stuck in {}, it is retried later", payment.id(), payment.state(), e);
            }
        });
    }
}
