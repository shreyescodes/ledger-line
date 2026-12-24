package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.PaymentId;
import java.time.Instant;
import java.util.UUID;

/** Remembers which webhook events were handled. */
public interface WebhookEvents {

    /** Returns false if this event was handled before. */
    boolean record(UUID eventId, String type, PaymentId payment, Instant now);

    /** Returns how many were deleted. */
    int deleteOlderThan(Instant cutoff, int limit);
}
