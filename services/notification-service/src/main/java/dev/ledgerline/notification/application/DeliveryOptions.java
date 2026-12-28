package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.RetryPlan;
import java.time.Duration;

/**
 * How webhooks are sent.
 *
 * @param atOnce how many may be on their way at the same time
 * @param perEndpoint an endpoint with this many on their way gets no more until some are done
 * @param lease how long a delivery belongs to whoever is sending it; longer than any attempt takes
 * @param secretOverlap how long the previous secret is still used after a change
 */
public record DeliveryOptions(int atOnce, int perEndpoint, Duration lease, Duration secretOverlap, RetryPlan retries) {}
