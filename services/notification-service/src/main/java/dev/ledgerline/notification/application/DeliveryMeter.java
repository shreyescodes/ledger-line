package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.Answer;
import dev.ledgerline.notification.domain.WebhookDelivery;

/** Counts what happens to webhooks. */
@FunctionalInterface
public interface DeliveryMeter {

    void attempted(Answer answer, WebhookDelivery after);
}
