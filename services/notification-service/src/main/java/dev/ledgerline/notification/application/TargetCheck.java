package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.WebhookException;
import java.net.URI;

/** Decides where webhooks may go. Merchants choose the URL, and it must not lead into our own network. */
@FunctionalInterface
public interface TargetCheck {

    /**
     * Looks at the URL, and at where its name leads right now.
     *
     * @throws WebhookException.UrlNotAllowed if we don't send there
     */
    void require(URI url);
}
