package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.WebhookEndpoint;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Webhook endpoints. Removed ones can't be found. */
public interface EndpointStore {

    /** Until the transaction ends, nobody else can add an endpoint to this account. */
    void lockAccount(UUID tenant, UUID account);

    /** False if the account already has an endpoint with this URL. */
    boolean insert(WebhookEndpoint endpoint);

    Optional<WebhookEndpoint> find(UUID tenant, UUID id);

    /** Like {@link #find}, and nobody else can change it until the transaction ends. */
    Optional<WebhookEndpoint> lock(UUID tenant, UUID id);

    /** Oldest first. */
    List<WebhookEndpoint> of(UUID tenant, UUID account);

    /** Saves the state and the secret's version; the rest never changes. */
    void save(WebhookEndpoint endpoint);
}
