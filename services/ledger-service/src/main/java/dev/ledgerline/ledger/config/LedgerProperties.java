package dev.ledgerline.ledger.config;

import dev.ledgerline.ledger.application.PostingStrategyName;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code ledger.*} settings. */
@ConfigurationProperties("ledger")
public record LedgerProperties(
        @DefaultValue Posting posting,
        @DefaultValue Verifier verifier,
        @DefaultValue Idempotency idempotency,
        @DefaultValue Holds holds,
        @DefaultValue Events events) {

    /**
     * How postings are made.
     *
     * @param strategy which overdraft-prevention strategy postings use (ADR-0014)
     * @param maxAttempts how often a posting that lost a race is tried before giving up
     * @param feeParts among how many parts a tenant's account for fees shares its postings (ADR-0047)
     */
    public record Posting(
            @DefaultValue("ORDERED_LOCKS") PostingStrategyName strategy,
            @DefaultValue("10") int maxAttempts,
            @DefaultValue("1") int feeParts) {}

    /**
     * The scheduled invariant verifier.
     *
     * @param enabled whether the scheduled invariant verifier runs
     * @param interval pause between verifier runs
     */
    public record Verifier(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("PT1M") Duration interval) {}

    /**
     * Idempotency keys (ADR-0015).
     *
     * @param ttl how long a key is remembered, at least; must outlast every client's retries
     * @param maxWait how long a duplicate waits for the original to finish before it gets a 409
     * @param cleanupInterval pause between runs of the job that deletes expired keys
     */
    public record Idempotency(
            @DefaultValue("P7D") Duration ttl,
            @DefaultValue("PT5S") Duration maxWait,
            @DefaultValue("PT10M") Duration cleanupInterval) {}

    /**
     * Holds (ADR-0016).
     *
     * @param expiryInterval pause between runs of the job that releases expired holds
     */
    public record Holds(@DefaultValue("PT1M") Duration expiryInterval) {}

    /**
     * The topic ledger events go to (ADR-0017).
     *
     * @param partitions how many consumers of one group can share the work at most
     * @param replicas brokers that keep a copy; 1 is for a single local broker only
     */
    public record Events(
            @DefaultValue("6") int partitions,
            @DefaultValue("1") int replicas) {}
}
