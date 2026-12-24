package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PspAnswer;
import java.time.Instant;
import java.util.Optional;

/** The PSP, behind a circuit breaker, a bulkhead, a time limit and retries (ADR-0021). */
public interface PspGateway {

    /**
     * Asks for permission to submit one payment. Empty if the circuit breaker is open or too many
     * calls are under way.
     *
     * <p>This is separate from sending because the saga has to save that it is about to send. If it
     * saved that first and were then turned away, the payment would look as if the PSP had it.
     */
    Optional<Submission> prepare();

    /** Asks what became of a payment. */
    PspAnswer status(PaymentTerms payment);

    /** How many queued payments are worth trying now. Zero while the breaker is open. */
    int capacity();

    /** Permission for one payment. Closing it gives back what wasn't used. */
    interface Submission extends AutoCloseable {

        /**
         * Sends the payment, several times if need be. The payment's id is the PSP's idempotency
         * key, so the PSP executes it at most once.
         *
         * @param validUntil the PSP must not execute it after this
         */
        PspAnswer send(PaymentTerms payment, Instant validUntil);

        @Override
        void close();
    }
}
