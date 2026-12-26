package dev.ledgerline.reconciliation.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code reconciliation.*} settings. The schedule, the chunk size and the retries are read where they
 * are used.
 *
 * @param timingWindowDays how many days one side may be behind the other
 * @param requireClosedDays whether only days that are over can be reconciled; false only for demos
 */
@ConfigurationProperties("reconciliation")
public record ReconciliationProperties(
        @DefaultValue("2") int timingWindowDays,
        @DefaultValue("true") boolean requireClosedDays,
        Client ledger,
        Client payments,
        Client psp) {

    /** Another service, and how long to wait for it. */
    public record Client(
            URI url,
            @DefaultValue("PT1S") Duration connectTimeout,
            @DefaultValue("PT10S") Duration readTimeout) {}
}
