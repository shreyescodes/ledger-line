package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.MerchantEvent;
import java.util.UUID;

/** Writes what is sent. */
@FunctionalInterface
public interface WebhookBody {

    /**
     * The body for one of the event's accounts.
     *
     * @param account whose endpoint it goes to
     */
    String of(MerchantEvent event, UUID account);
}
