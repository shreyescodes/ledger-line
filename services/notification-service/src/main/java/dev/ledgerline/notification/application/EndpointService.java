package dev.ledgerline.notification.application;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.notification.domain.WebhookEndpoint;
import dev.ledgerline.notification.domain.WebhookEndpoint.State;
import dev.ledgerline.notification.domain.WebhookException.EndpointExists;
import dev.ledgerline.notification.domain.WebhookException.TooManyEndpoints;
import dev.ledgerline.notification.domain.WebhookException.UnknownEndpoint;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

/** Lets merchants say where they want to hear about their payments (ADR-0035). */
public final class EndpointService {

    private final Transactions transactions;
    private final EndpointStore endpoints;
    private final WebhookSecrets secrets;
    private final TargetCheck targets;
    private final AuditTrail audit;
    private final IdGenerator ids;
    private final Clock clock;
    private final int perAccount;

    /**
     * Creates the service.
     *
     * @param perAccount how many endpoints one account can have
     */
    public EndpointService(
            Transactions transactions,
            EndpointStore endpoints,
            WebhookSecrets secrets,
            TargetCheck targets,
            AuditTrail audit,
            IdGenerator ids,
            Clock clock,
            int perAccount) {
        this.transactions = transactions;
        this.endpoints = endpoints;
        this.secrets = secrets;
        this.targets = targets;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
        this.perAccount = perAccount;
    }

    /** An endpoint and the secret its webhooks are signed with. */
    public record WithSecret(WebhookEndpoint endpoint, String secret) {

        /** Not the generated one, which would print the secret. */
        @Override
        public String toString() {
            return "WithSecret[" + endpoint + "]";
        }
    }

    public WithSecret register(UUID tenant, UUID account, URI url) {
        targets.require(url); // before the transaction: it waits for DNS
        return transactions.inTransaction(() -> {
            endpoints.lockAccount(tenant, account);
            if (endpoints.of(tenant, account).size() >= perAccount) {
                throw new TooManyEndpoints(perAccount);
            }
            WebhookEndpoint endpoint = WebhookEndpoint.create(ids.next(), tenant, account, url, clock.instant());
            if (!endpoints.insert(endpoint)) {
                throw new EndpointExists();
            }
            audit.changed(target(endpoint));
            return withSecret(endpoint);
        });
    }

    public WebhookEndpoint view(UUID tenant, UUID id) {
        return endpoints.find(tenant, id).orElseThrow(() -> new UnknownEndpoint(id));
    }

    public List<WebhookEndpoint> of(UUID tenant, UUID account) {
        return endpoints.of(tenant, account);
    }

    /** Starts sending again after the receiver said it was gone. What waited is sent as well. */
    public WebhookEndpoint enable(UUID tenant, UUID id) {
        return change(
                tenant,
                id,
                endpoint -> endpoint.state() == State.ACTIVE ? endpoint : endpoint.in(State.ACTIVE, clock.instant()));
    }

    public void remove(UUID tenant, UUID id) {
        var _ = change(tenant, id, endpoint -> endpoint.in(State.REMOVED, clock.instant()));
    }

    /** Replaces the secret. For a while webhooks are signed with the old one too. */
    public WithSecret newSecret(UUID tenant, UUID id) {
        return withSecret(change(tenant, id, endpoint -> endpoint.withNextSecret(clock.instant())));
    }

    private WebhookEndpoint change(UUID tenant, UUID id, UnaryOperator<WebhookEndpoint> change) {
        return transactions.inTransaction(() -> {
            WebhookEndpoint before = endpoints.lock(tenant, id).orElseThrow(() -> new UnknownEndpoint(id));
            WebhookEndpoint after = change.apply(before);
            if (!after.equals(before)) {
                endpoints.save(after);
                audit.changed(target(after));
            }
            return after;
        });
    }

    private WithSecret withSecret(WebhookEndpoint endpoint) {
        return new WithSecret(endpoint, secrets.of(endpoint.id(), endpoint.secretVersion()));
    }

    private static String target(WebhookEndpoint endpoint) {
        return "webhook endpoint " + endpoint.id();
    }
}
