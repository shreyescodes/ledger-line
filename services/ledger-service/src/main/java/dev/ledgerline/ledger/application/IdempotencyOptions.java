package dev.ledgerline.ledger.application;

import java.time.Duration;

/**
 * How idempotency keys behave.
 *
 * @param ttl how long a key is remembered, at least. Must outlast every client's retries.
 * @param maxWait how long a duplicate waits for the original to finish before it gets a 409
 */
public record IdempotencyOptions(Duration ttl, Duration maxWait) {

    public IdempotencyOptions {
        if (!ttl.isPositive()) {
            throw new IllegalArgumentException("ttl must be positive");
        }
        // Postgres counts lock timeouts in milliseconds and reads 0 as "wait forever".
        if (maxWait.toMillis() < 1) {
            throw new IllegalArgumentException("maxWait must be at least 1 ms");
        }
    }
}
