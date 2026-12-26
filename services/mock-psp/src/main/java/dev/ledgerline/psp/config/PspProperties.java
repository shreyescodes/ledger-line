package dev.ledgerline.psp.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code psp.*} settings.
 *
 * @param controlEnabled whether the control API exists
 * @param silence how long a request that is never answered is kept open
 * @param disputeFee fee per chargeback, in minor units
 */
@ConfigurationProperties("psp")
public record PspProperties(
        @DefaultValue("false") boolean controlEnabled,
        @DefaultValue("PT30S") Duration silence,
        @DefaultValue("15000") long disputeFee,
        @DefaultValue Webhook webhook) {

    /**
     * Where webhooks go.
     *
     * @param url leave it out to send none
     * @param secret shared with the receiver, who uses it to check the signature
     * @param maxAttempts deliveries tried per event
     * @param firstPause pause after the first failed attempt; it doubles each time
     */
    public record Webhook(
            URI url,
            @DefaultValue("") String secret,
            @DefaultValue("8") int maxAttempts,
            @DefaultValue("PT0.5S") Duration firstPause) {

        /** Not the generated one, which would print the secret. */
        @Override
        public String toString() {
            return "Webhook[url=" + url + "]";
        }
    }
}
