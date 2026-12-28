package dev.ledgerline.payment.config;

import dev.ledgerline.payment.adapter.out.psp.ResilientPspGateway;
import dev.ledgerline.payment.adapter.out.redis.RedisRateLimiter;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code payment.*} settings. The defaults are the business policies of DOMAIN.md §10.
 *
 * @param merchantFeeBasisPoints what a merchant pays on a payment
 * @param rateLimit how fast one tenant may send requests
 */
@ConfigurationProperties("payment")
public record PaymentProperties(
        @DefaultValue("200") int merchantFeeBasisPoints,
        Api api,
        Saga saga,
        LedgerClient ledger,
        Psp psp,
        Webhooks webhooks,
        Collect collect,
        RedisRateLimiter.Settings rateLimit,
        Events events) {

    /**
     * The public API.
     *
     * @param patience how long a request waits for its payment before it answers "in progress"
     * @param idempotencyTtl how long a key is remembered; longer than any client's retries
     */
    public record Api(
            @DefaultValue("PT2S") Duration patience,
            @DefaultValue("P7D") Duration idempotencyTtl) {}

    /**
     * The saga.
     *
     * @param pollInterval pause between looks for payments that are due
     * @param background payments worked on in the background at once
     * @param lease how long a payment belongs to whoever is working on it
     * @param queueLimit how long a payment waits for the PSP before it is given up
     * @param pollingBudget how long an unknown outcome is polled before it is escalated
     */
    public record Saga(
            @DefaultValue("PT0.5S") Duration pollInterval,
            @DefaultValue("50") int background,
            @DefaultValue("PT1M") Duration lease,
            @DefaultValue("PT24H") Duration queueLimit,
            @DefaultValue("PT30M") Duration pollingBudget,
            Pause polling,
            Pause retry) {}

    /** Pauses that double from {@code first} to {@code max}. */
    public record Pause(Duration first, Duration max) {}

    public record LedgerClient(
            URI url,
            @DefaultValue("PT1S") Duration connectTimeout,
            @DefaultValue("PT5S") Duration readTimeout) {}

    /**
     * The PSP.
     *
     * @param validity how long after submission the PSP may still execute a payment
     * @param clockMargin how far the PSP's clock may be off
     */
    public record Psp(
            URI url,
            @DefaultValue("PT1S") Duration connectTimeout,
            @DefaultValue("PT5M") Duration validity,
            @DefaultValue("PT1M") Duration clockMargin,
            ResilientPspGateway.Settings resilience) {}

    /**
     * Webhooks from the PSP.
     *
     * @param secrets the current one, and the previous one while it is being replaced
     * @param tolerance how old a signature may be
     * @param rememberFor how long an event's id is remembered
     */
    public record Webhooks(
            @DefaultValue List<String> secrets,
            @DefaultValue("PT5M") Duration tolerance,
            @DefaultValue("P30D") Duration rememberFor) {

        /** Not the generated one, which would print the secrets. */
        @Override
        public String toString() {
            return "Webhooks[" + secrets.size() + " secrets]";
        }
    }

    /**
     * Collect requests.
     *
     * @param validity how long a customer has to decide, unless the merchant says otherwise
     * @param pollInterval pause between looks for requests whose time is up
     */
    public record Collect(
            @DefaultValue("PT30M") Duration validity,
            @DefaultValue("PT1S") Duration pollInterval) {}

    /**
     * The topic payment events go to.
     *
     * @param partitions how many consumers of one group can share the work at most
     * @param replicas brokers that keep a copy; 1 is for a single local broker only
     */
    public record Events(
            @DefaultValue("6") int partitions,
            @DefaultValue("1") int replicas) {}
}
