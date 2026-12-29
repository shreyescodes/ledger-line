package dev.ledgerline.common.metrics;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;

/**
 * What a job last read for a metric, and only as long as it is fresh. If reading fails, the value is
 * gone at once. If the job hangs, for example behind a lock, it is gone when it gets too old. An old
 * number would look like a current one, and mostly like a good one.
 */
public final class Reading<T> {

    private final Clock clock;
    private final Duration maxAge;

    /** Null while we don't know. */
    private volatile Taken<T> latest;

    /** The maximum age should leave room for a few turns of the job. */
    public Reading(Clock clock, Duration maxAge) {
        this.clock = clock;
        this.maxAge = maxAge;
    }

    /** Reads it again. If that fails, nothing is known until the next time. */
    public void take(Supplier<T> source) {
        Taken<T> taken = null;
        try {
            taken = new Taken<>(source.get(), clock.instant());
        } finally {
            latest = taken;
        }
    }

    /** A number from it, or NaN if we don't know. */
    public double number(ToDoubleFunction<? super T> number) {
        Taken<T> now = latest;
        return now == null || now.at().plus(maxAge).isBefore(clock.instant())
                ? Double.NaN
                : number.applyAsDouble(now.value());
    }

    private record Taken<T>(T value, Instant at) {}
}
