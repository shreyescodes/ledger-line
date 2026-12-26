package dev.ledgerline.payment.application;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Exponential backoff with jitter: the pause doubles up to a limit, and each one is somewhere
 * between half and all of that. Without jitter, payments that failed together retry together.
 */
public record Backoff(Duration first, Duration max) {

    /**
     * The pause before the next attempt.
     *
     * @param attempts how many attempts failed before this one
     */
    public Duration pause(int attempts, RandomGenerator random) {
        // 2^20 times anything sensible is above any limit, and shifting further would overflow.
        long full = Math.min(max.toMillis(), first.toMillis() * (1L << Math.min(attempts, 20)));
        return Duration.ofMillis(random.nextLong(full / 2, full + 1));
    }
}
