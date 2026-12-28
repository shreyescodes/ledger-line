package dev.ledgerline.notification.domain;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Where a merchant wants to hear about its account.
 *
 * @param account whose payments and collect requests it hears about
 * @param secretVersion counts the secrets it has had, from 1
 * @param secretSince since when the current secret is used
 */
public record WebhookEndpoint(
        UUID id,
        UUID tenant,
        UUID account,
        URI url,
        State state,
        Instant stateSince,
        int secretVersion,
        Instant secretSince,
        Instant createdAt) {

    /** What we send there. */
    public enum State {
        ACTIVE,
        /** Nothing for now: the receiver answered 410 Gone. Webhooks wait until it is enabled again. */
        GONE,
        /** Nothing, ever again. */
        REMOVED
    }

    /** A new endpoint with its first secret. */
    public static WebhookEndpoint create(UUID id, UUID tenant, UUID account, URI url, Instant now) {
        return new WebhookEndpoint(id, tenant, account, url, State.ACTIVE, now, 1, now, now);
    }

    public WebhookEndpoint in(State next, Instant now) {
        return new WebhookEndpoint(id, tenant, account, url, next, now, secretVersion, secretSince, createdAt);
    }

    public WebhookEndpoint withNextSecret(Instant now) {
        return new WebhookEndpoint(id, tenant, account, url, state, stateSince, secretVersion + 1, now, createdAt);
    }

    /**
     * The secrets to sign with. For a while after a change that includes the previous one, so the
     * merchant can switch without missing a webhook.
     */
    public List<Integer> secretsInUse(Instant now, Duration overlap) {
        boolean both = secretVersion > 1 && now.isBefore(secretSince.plus(overlap));
        return both ? List.of(secretVersion, secretVersion - 1) : List.of(secretVersion);
    }
}
