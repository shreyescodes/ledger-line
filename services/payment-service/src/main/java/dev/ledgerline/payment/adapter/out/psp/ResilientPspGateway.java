package dev.ledgerline.payment.adapter.out.psp;

import dev.ledgerline.payment.application.PspGateway;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PspAnswer;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig.SlidingWindowType;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Protects us from a slow or broken PSP, and the PSP from us (ADR-0021). From the outside in:
 *
 * <ul>
 *   <li>bulkhead: only so many payments talk to the PSP at once;
 *   <li>retry: a failed attempt is repeated after a growing, random pause;
 *   <li>circuit breaker: every attempt counts, and after too many bad ones no more are made;
 *   <li>time limit: an attempt ends in time, whatever the connection is doing.
 * </ul>
 *
 * <p>Submissions and status checks have a breaker and a bulkhead each. Otherwise a flood of status
 * checks could block new payments, or failing payments could block the checks that settle old ones.
 */
public final class ResilientPspGateway implements PspGateway {

    private static final Logger LOG = LoggerFactory.getLogger(ResilientPspGateway.class);

    private final PspClient psp;
    private final ExecutorService threads;
    private final Settings settings;
    private final Bulkhead submitBulkhead;
    private final Bulkhead statusBulkhead;
    private final CircuitBreaker submitBreaker;
    private final CircuitBreaker statusBreaker;
    private final Retry retry;
    private final TimeLimiter timeLimiter;

    /**
     * How patient we are.
     *
     * @param timeLimit for one attempt, from connecting to the last byte
     * @param attempts how often a payment is sent at most
     * @param firstPause pause after the first failed attempt; it doubles each time, and up to half
     *     of it is random
     * @param concurrentCalls payments in contact with the PSP at once, and as many status checks
     * @param maxWait how long a payment waits for its turn if there are too many
     */
    public record Settings(
            Duration timeLimit,
            int attempts,
            Duration firstPause,
            int concurrentCalls,
            Duration maxWait,
            Breaker breaker) {}

    /**
     * When to stop calling, and when to try again.
     *
     * @param window how many of the latest attempts count
     * @param minimumCalls attempts needed before the breaker can open
     * @param failurePercent failed attempts that open it
     * @param slowCall how long an attempt takes to count as slow
     * @param slowPercent slow attempts that open it
     * @param openFor how long it stays open
     * @param trialCalls attempts let through after that. They decide whether it closes again.
     */
    public record Breaker(
            int window,
            int minimumCalls,
            int failurePercent,
            Duration slowCall,
            int slowPercent,
            Duration openFor,
            int trialCalls) {}

    /**
     * Wires everything up.
     *
     * @param breakers from {@link #breakers}
     */
    public ResilientPspGateway(
            PspClient psp,
            ExecutorService threads,
            Settings settings,
            CircuitBreakerRegistry breakers,
            MeterRegistry meters) {
        this.psp = psp;
        this.threads = threads;
        this.settings = settings;

        BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom()
                .maxConcurrentCalls(settings.concurrentCalls())
                .maxWaitDuration(settings.maxWait())
                .build());
        this.submitBulkhead = bulkheads.bulkhead("psp-submit");
        this.statusBulkhead = bulkheads.bulkhead("psp-status");

        this.submitBreaker = breakers.circuitBreaker("psp-submit");
        this.statusBreaker = breakers.circuitBreaker("psp-status");
        breakers.getAllCircuitBreakers()
                .forEach(one -> one.getEventPublisher()
                        .onStateTransition(event -> LOG.warn(
                                "Circuit breaker {}: {}", event.getCircuitBreakerName(), event.getStateTransition())));

        RetryRegistry retries = RetryRegistry.of(RetryConfig.<Attempt>custom()
                .maxAttempts(settings.attempts())
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        settings.firstPause().toMillis(), 2.0, 0.5))
                .retryOnResult(Attempt::worthRepeating)
                .build());
        this.retry = retries.retry("psp-submit");
        this.timeLimiter = TimeLimiter.of(settings.timeLimit());

        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(breakers).bindTo(meters);
        TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(meters);
        TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(meters);
    }

    /** The circuit breakers' configuration. */
    public static CircuitBreakerRegistry breakers(Settings settings) {
        Breaker breaker = settings.breaker();
        return CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowType(SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(breaker.window())
                .minimumNumberOfCalls(breaker.minimumCalls())
                .failureRateThreshold(breaker.failurePercent())
                .slowCallDurationThreshold(breaker.slowCall())
                .slowCallRateThreshold(breaker.slowPercent())
                .waitDurationInOpenState(breaker.openFor())
                .permittedNumberOfCallsInHalfOpenState(breaker.trialCalls())
                // Without this it only half-opens when somebody calls, and while it is open the
                // queue makes no calls.
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordResult(answer -> !reached(answer))
                .build());
    }

    /** Whether the PSP itself answered, with whatever it had to say. Anything else is a failed call. */
    private static boolean reached(Object answer) {
        return !(answer instanceof PspAnswer.NoAnswer || answer instanceof PspAnswer.NeverSent);
    }

    /** Runs something whenever the breaker starts to let payments through again. */
    public void whenItAcceptsPayments(Runnable listener) {
        submitBreaker.getEventPublisher().onStateTransition(event -> {
            CircuitBreaker.State now = event.getStateTransition().getToState();
            if (now == CircuitBreaker.State.HALF_OPEN || now == CircuitBreaker.State.CLOSED) {
                listener.run();
            }
        });
    }

    @Override
    public int capacity() {
        return switch (submitBreaker.getState()) {
            case OPEN, FORCED_OPEN -> 0;
            case HALF_OPEN -> settings.breaker().trialCalls();
            case CLOSED, DISABLED, METRICS_ONLY -> submitBulkhead.getMetrics().getAvailableConcurrentCalls();
        };
    }

    @Override
    public Optional<Submission> prepare() {
        if (!submitBulkhead.tryAcquirePermission()) {
            return Optional.empty();
        }
        if (!submitBreaker.tryAcquirePermission()) {
            submitBulkhead.releasePermission();
            return Optional.empty();
        }
        return Optional.of(new PermittedSubmission());
    }

    /** Has no retries of its own: the saga asks again anyway, with a much longer pause. */
    @Override
    public PspAnswer status(PaymentTerms payment) {
        if (!statusBulkhead.tryAcquirePermission()) {
            return new PspAnswer.NoAnswer("too many status checks at once");
        }
        try {
            if (!statusBreaker.tryAcquirePermission()) {
                return new PspAnswer.NoAnswer("the breaker for status checks is open");
            }
            return attempt(statusBreaker, () -> psp.status(payment));
        } finally {
            statusBulkhead.releasePermission();
        }
    }

    /** Makes one call and tells the breaker how it went. The caller has the breaker's permission. */
    private PspAnswer attempt(CircuitBreaker breaker, Callable<PspAnswer> call) {
        long start = breaker.getCurrentTimestamp();
        PspAnswer answer;
        try {
            // The limit covers the whole call. The HTTP client's own timeout stops at the headers.
            answer = timeLimiter.executeFutureSupplier(() -> threads.submit(call));
        } catch (TimeoutException _) {
            answer = new PspAnswer.NoAnswer("no answer within " + settings.timeLimit());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            answer = PspClient.failure(e);
        } catch (Exception e) {
            answer = PspClient.failure(e);
        }
        breaker.onResult(breaker.getCurrentTimestamp() - start, breaker.getTimestampUnit(), answer);
        return answer;
    }

    private record Attempt(PspAnswer answer, boolean worthRepeating) {}

    private final class PermittedSubmission implements Submission {

        /** The permission from {@link #prepare}. The first attempt uses it, later ones get their own. */
        private boolean unused = true;

        private boolean closed;
        private PspAnswer last;
        /** One attempt that may have arrived is enough: from then on "never sent" isn't true any more. */
        private boolean maybeSent;

        @Override
        public PspAnswer send(PaymentTerms payment, Instant validUntil) {
            PspAnswer answer =
                    retry.executeSupplier(() -> once(payment, validUntil)).answer();
            return maybeSent && answer instanceof PspAnswer.NeverSent(var why) ? new PspAnswer.NoAnswer(why) : answer;
        }

        private Attempt once(PaymentTerms payment, Instant validUntil) {
            if (!unused && !submitBreaker.tryAcquirePermission()) {
                return new Attempt(last, false);
            }
            unused = false;
            last = attempt(submitBreaker, () -> psp.submit(payment, validUntil));
            maybeSent |= last instanceof PspAnswer.NoAnswer;
            return new Attempt(last, !reached(last));
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (unused) {
                submitBreaker.releasePermission();
            }
            submitBulkhead.releasePermission();
        }
    }
}
