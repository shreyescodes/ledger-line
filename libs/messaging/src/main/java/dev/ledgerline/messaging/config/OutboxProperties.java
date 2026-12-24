package dev.ledgerline.messaging.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code messaging.outbox.*} settings.
 *
 * @param relayEnabled whether this instance publishes events; they are written either way
 * @param pollInterval pause between looks at the outbox when it is empty
 * @param batchSize events per database transaction of the relay
 * @param sendTimeout how long to wait for the broker to confirm a batch
 * @param retention how long published events stay in the table, for investigations
 */
@ConfigurationProperties("messaging.outbox")
public record OutboxProperties(
        @DefaultValue("true") boolean relayEnabled,
        @DefaultValue("PT0.2S") Duration pollInterval,
        @DefaultValue("500") int batchSize,
        @DefaultValue("PT30S") Duration sendTimeout,
        @DefaultValue("P7D") Duration retention) {

    public OutboxProperties {
        if (batchSize < 1) {
            throw new IllegalArgumentException("messaging.outbox.batch-size must be at least 1");
        }
    }
}
