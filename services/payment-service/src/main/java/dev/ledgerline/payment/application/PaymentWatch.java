package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentState;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Waits a little for a payment on behalf of a caller who would like to hear the end of it. */
public final class PaymentWatch {

    private static final long LOOK_AGAIN_MILLIS = 25;

    private final PaymentStore payments;
    private final Duration patience;

    /**
     * Waits the same time for everybody.
     *
     * @param patience how long at most
     */
    public PaymentWatch(PaymentStore payments, Duration patience) {
        this.payments = payments;
        this.patience = patience;
    }

    /**
     * Returns when the payment is finished or stuck waiting for the PSP, or when patience runs out.
     *
     * @param running the caller's own work on the payment; null if someone else does it
     */
    Payment follow(PaymentId id, Future<?> running) {
        long deadline = System.nanoTime() + patience.toNanos();
        try {
            if (running != null) {
                running.get(patience.toMillis(), TimeUnit.MILLISECONDS);
            }
            Payment payment = current(id);
            while (!atRest(payment) && System.nanoTime() < deadline) {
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

    private static boolean atRest(Payment payment) {
        return payment.state().isFinal()
                || payment.state() == PaymentState.PENDING_PSP
                || payment.state() == PaymentState.PSP_UNKNOWN;
    }

    private Payment current(PaymentId id) {
        return payments.find(id).orElseThrow(() -> new IllegalStateException("payment " + id + " disappeared"));
    }
}
