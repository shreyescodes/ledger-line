package dev.ledgerline.notification.application;

import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import dev.ledgerline.notification.domain.WebhookEndpoint;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Webhooks on their way to merchants. */
public interface DeliveryStore {

    /** Adds a delivery, as part of the current trace. Does nothing if this endpoint already has this event. */
    void add(WebhookDelivery delivery);

    Optional<WebhookDelivery> lock(UUID tenant, UUID endpoint, UUID id);

    /**
     * An endpoint's deliveries, oldest first.
     *
     * @param state only those in this state; null for all
     * @param after only those after this one; null to start at the beginning
     */
    List<WebhookDelivery> of(UUID tenant, UUID endpoint, State state, UUID after, int limit);

    /** Saves how far it got. */
    void save(WebhookDelivery delivery);

    /**
     * Takes deliveries that are due, of any tenant. Until {@code leaseUntil} nobody else gets them. If
     * their result isn't saved by then, because we crashed, they are due again.
     *
     * @param perEndpoint so that one endpoint with a long queue doesn't keep the others waiting
     * @param except endpoints that have enough to do already
     */
    List<Due> claim(Instant now, Instant leaseUntil, int perEndpoint, int limit, Set<UUID> except);

    /** Deletes up to {@code limit} deliveries from before {@code cutoff}, whatever became of them. */
    int forget(Instant cutoff, int limit);

    /**
     * A delivery and where it goes.
     *
     * @param trace the trace of the event it announces, which every attempt belongs to. Null if there is
     *     none
     */
    record Due(WebhookDelivery delivery, WebhookEndpoint endpoint, String trace) {}
}
