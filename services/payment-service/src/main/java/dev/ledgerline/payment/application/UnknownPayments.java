package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.PaymentId;
import java.time.Instant;
import java.util.UUID;

/** Webhooks about payments that we don't have. Nobody knows whose they are, so no tenant sees them. */
public interface UnknownPayments {

    /** Opens an incident, unless this event was reported before. */
    void report(UUID event, String type, PaymentId payment, String detail, Instant now);
}
