package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.TenantId;
import java.time.Duration;
import java.util.Optional;

/** Keeps one tenant from using up what all of them share (ADR-0032). */
public interface RateLimiter {

    /**
     * Counts one request.
     *
     * @return empty if the tenant may send it, otherwise how long until it may send the next one
     */
    Optional<Duration> take(TenantId tenant);
}
