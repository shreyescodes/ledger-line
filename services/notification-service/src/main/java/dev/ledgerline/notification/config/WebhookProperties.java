package dev.ledgerline.notification.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.webhooks.*} settings.
 *
 * @param key all signing secrets are derived from it; at least 32 characters
 * @param endpointsPerAccount how many endpoints one account can have
 * @param allowAnyTarget also send to plain HTTP and to our own network; never in production
 */
@ConfigurationProperties("notification.webhooks")
record WebhookProperties(
        @DefaultValue("") String key,
        @DefaultValue("5") int endpointsPerAccount,
        @DefaultValue("false") boolean allowAnyTarget) {

    /** Not the generated one, which would print the key. */
    @Override
    public String toString() {
        return "WebhookProperties[]";
    }
}
