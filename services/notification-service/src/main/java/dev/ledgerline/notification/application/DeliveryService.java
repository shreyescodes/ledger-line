package dev.ledgerline.notification.application;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.notification.domain.MerchantEvent;
import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import dev.ledgerline.notification.domain.WebhookEndpoint;
import dev.ledgerline.notification.domain.WebhookException.UnknownDelivery;
import dev.ledgerline.notification.domain.WebhookException.UnknownEndpoint;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Decides which endpoints hear about an event, and shows merchants what was sent. */
public final class DeliveryService {

    private final Transactions transactions;
    private final EndpointStore endpoints;
    private final DeliveryStore deliveries;
    private final WebhookBody bodies;
    private final AuditTrail audit;
    private final IdGenerator ids;
    private final Clock clock;

    public DeliveryService(
            Transactions transactions,
            EndpointStore endpoints,
            DeliveryStore deliveries,
            WebhookBody bodies,
            AuditTrail audit,
            IdGenerator ids,
            Clock clock) {
        this.transactions = transactions;
        this.endpoints = endpoints;
        this.deliveries = deliveries;
        this.bodies = bodies;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * Puts the event on its way to every endpoint of its accounts, also to those that are gone for
     * now. Call it in the transaction that marks the event as handled: nothing is sent here.
     */
    public void announce(MerchantEvent event) {
        Instant now = clock.instant();
        for (UUID account : event.accounts()) {
            List<WebhookEndpoint> listening = endpoints.of(event.tenant(), account);
            if (listening.isEmpty()) {
                continue;
            }
            String body = bodies.of(event, account);
            for (WebhookEndpoint endpoint : listening) {
                deliveries.add(WebhookDelivery.create(
                        ids.next(), event.tenant(), endpoint.id(), event.id(), event.type(), body, now));
            }
        }
    }

    /**
     * What was or will be sent to an endpoint, oldest first.
     *
     * @param state only those in this state; null for all
     * @param after the last one of the previous page; null for the first page
     */
    public List<WebhookDelivery> of(UUID tenant, UUID endpoint, State state, UUID after, int limit) {
        requireEndpoint(tenant, endpoint);
        return deliveries.of(tenant, endpoint, state, after, limit);
    }

    /** Sends one again that was given up, or that the merchant lost. */
    public WebhookDelivery sendAgain(UUID tenant, UUID endpoint, UUID id) {
        return transactions.inTransaction(() -> {
            requireEndpoint(tenant, endpoint);
            WebhookDelivery before = deliveries.lock(tenant, endpoint, id).orElseThrow(() -> new UnknownDelivery(id));
            WebhookDelivery after = before.again(clock.instant());
            if (!after.equals(before)) {
                deliveries.save(after);
                audit.changed("webhook delivery " + id);
            }
            return after;
        });
    }

    private void requireEndpoint(UUID tenant, UUID id) {
        if (endpoints.find(tenant, id).isEmpty()) {
            throw new UnknownEndpoint(id);
        }
    }
}
