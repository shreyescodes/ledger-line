package dev.ledgerline.notification.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code notification.webhooks.*} settings.
 *
 * @param key all signing secrets are derived from it; at least 32 characters
 * @param endpointsPerAccount how many endpoints one account can have
 * @param allowAnyTarget also send to plain HTTP and to our own network; never in production
 * @param secretOverlap how long the previous secret is still used after a change
 * @param pollInterval pause between looks for webhooks that are due
 * @param connectTimeout how long a receiver has to accept a connection
 * @param timeout how long it has to answer
 * @param lease how long a webhook belongs to whoever is sending it; longer than the timeout
 * @param atOnce how many may be on their way at the same time
 * @param perEndpoint an endpoint with this many on their way gets no more until some are done
 * @param retries pauses before the second attempt, the third, and so on
 * @param keep how long merchants can look up a delivery and have it sent again
 */
@ConfigurationProperties("notification.webhooks")
record WebhookProperties(
        @DefaultValue("") String key,
        @DefaultValue("5") int endpointsPerAccount,
        @DefaultValue("false") boolean allowAnyTarget,
        @DefaultValue("P1D") Duration secretOverlap,
        @DefaultValue("PT0.2S") Duration pollInterval,
        @DefaultValue("PT5S") Duration connectTimeout,
        @DefaultValue("PT15S") Duration timeout,
        @DefaultValue("PT1M") Duration lease,
        @DefaultValue("100") int atOnce,
        @DefaultValue("10") int perEndpoint,
        List<Duration> retries,
        @DefaultValue("P30D") Duration keep) {

    WebhookProperties {
        if (lease.compareTo(timeout.multipliedBy(2)) < 0) {
            throw new IllegalArgumentException("a lease of " + lease + " is too short for a timeout of " + timeout
                    + ": it has to be twice as long");
        }
    }

    /** Not the generated one, which would print the key. */
    @Override
    public String toString() {
        return "WebhookProperties[]";
    }
}
