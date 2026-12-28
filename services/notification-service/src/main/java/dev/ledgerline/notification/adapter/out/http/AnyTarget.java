package dev.ledgerline.notification.adapter.out.http;

import dev.ledgerline.notification.application.TargetCheck;
import dev.ledgerline.notification.domain.WebhookException.UrlNotAllowed;
import java.net.URI;

/** Lets webhooks go anywhere, for tests and for receivers on a developer's own machine. */
public final class AnyTarget implements TargetCheck {

    @Override
    public void require(URI url) {
        boolean web = "http".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme());
        if (!web || url.getHost() == null) {
            throw new UrlNotAllowed("a webhook URL starts with http:// or https://");
        }
    }
}
