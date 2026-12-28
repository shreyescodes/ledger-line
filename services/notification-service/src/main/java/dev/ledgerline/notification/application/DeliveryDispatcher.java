package dev.ledgerline.notification.application;

import dev.ledgerline.common.log.LogContext;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.common.webhook.StandardWebhook;
import dev.ledgerline.notification.application.DeliveryStore.Due;
import dev.ledgerline.notification.domain.Answer;
import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import dev.ledgerline.notification.domain.WebhookEndpoint;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends webhooks that are due. Several instances of the service can do this at the same time: a
 * delivery is claimed in the database first. No transaction is open while we wait for a receiver.
 *
 * <p>A crash between sending and saving the result means that it is sent again. That can't be
 * avoided, only recognised, which is what the event's id is for.
 */
public final class DeliveryDispatcher {

    private static final Logger LOG = LoggerFactory.getLogger(DeliveryDispatcher.class);

    private final Transactions transactions;
    private final DeliveryStore deliveries;
    private final EndpointStore endpoints;
    private final WebhookSecrets secrets;
    private final WebhookSender sender;
    private final DeliveryMeter meter;
    private final ExecutorService workers;
    private final RandomGenerator random;
    private final Clock clock;
    private final Traces traces;
    private final DeliveryOptions options;
    /** How many are on their way, for each endpoint that has any. */
    private final Map<UUID, Integer> underWay = new ConcurrentHashMap<>();

    /** Starts nothing by itself. */
    public DeliveryDispatcher(
            Transactions transactions,
            DeliveryStore deliveries,
            EndpointStore endpoints,
            WebhookSecrets secrets,
            WebhookSender sender,
            DeliveryMeter meter,
            ExecutorService workers,
            RandomGenerator random,
            Clock clock,
            Traces traces,
            DeliveryOptions options) {
        this.transactions = transactions;
        this.deliveries = deliveries;
        this.endpoints = endpoints;
        this.secrets = secrets;
        this.sender = sender;
        this.meter = meter;
        this.workers = workers;
        this.random = random;
        this.clock = clock;
        this.traces = traces;
        this.options = options;
    }

    /** Takes what is due, as much as fits, and sends it in the background. Call it from one thread. */
    public void sendDue() {
        int free = options.atOnce()
                - underWay.values().stream().mapToInt(Integer::intValue).sum();
        if (free <= 0) {
            return;
        }
        Set<UUID> busy = underWay.entrySet().stream()
                .filter(endpoint -> endpoint.getValue() >= options.perEndpoint())
                .map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
        Instant now = clock.instant();
        List<Due> claimed = deliveries.claim(now, now.plus(options.lease()), options.perEndpoint(), free, busy);
        for (Due due : claimed) {
            UUID endpoint = due.endpoint().id();
            var _ = underWay.merge(endpoint, 1, Integer::sum);
            var _ = workers.submit(() -> {
                try {
                    TenantScope.run(
                            due.delivery().tenant(),
                            () -> LogContext.run(
                                    LogContext.WEBHOOK,
                                    due.delivery().id(),
                                    () -> traces.run(due.trace(), "webhook.attempt", () -> send(due))));
                } finally {
                    var _ = underWay.computeIfPresent(endpoint, (_, count) -> count == 1 ? null : count - 1);
                }
            });
        }
    }

    private void send(Due due) {
        WebhookDelivery delivery = due.delivery();
        try {
            Answer answer = sender.send(sign(due));
            WebhookDelivery after = delivery.after(answer, clock.instant(), options.retries(), random);
            save(delivery, answer, after);
            meter.attempted(answer, after);
            if (after.state() == State.DEAD) {
                LOG.warn(
                        "Gave up on webhook {} after {} attempts, the last one: {}",
                        after.id(),
                        after.attempts(),
                        answer.label());
            }
        } catch (RuntimeException e) {
            // Nothing is lost: the lease runs out and somebody sends it again.
            LOG.error("Webhook {} got stuck, it is sent again later", delivery.id(), e);
        }
    }

    private WebhookSender.Signed sign(Due due) {
        WebhookEndpoint endpoint = due.endpoint();
        WebhookDelivery delivery = due.delivery();
        Instant now = clock.instant();
        byte[] body = delivery.body().getBytes(StandardCharsets.UTF_8);
        String signatures = endpoint.secretsInUse(now, options.secretOverlap()).stream()
                .map(version -> secrets.of(endpoint.id(), version))
                .map(secret -> StandardWebhook.sign(secret, delivery.event().toString(), now, body))
                .collect(Collectors.joining(" "));
        return new WebhookSender.Signed(endpoint.url(), delivery.event(), now, signatures, delivery.body());
    }

    private void save(WebhookDelivery before, Answer answer, WebhookDelivery after) {
        var _ = transactions.inTransaction(() -> {
            // If this took longer than the lease, somebody else may have sent it too. A delivery that
            // got through stays delivered, whoever is last.
            WebhookDelivery current = deliveries
                    .lock(before.tenant(), before.endpoint(), before.id())
                    .orElse(null);
            boolean overtaken =
                    current == null || current.state() != State.PENDING || current.attempts() != before.attempts();
            if (!overtaken || (current != null && after.state() == State.DELIVERED)) {
                deliveries.save(after);
            }
            if (answer instanceof Answer.Gone) {
                endpoints
                        .lock(before.tenant(), before.endpoint())
                        .filter(endpoint -> endpoint.state() == WebhookEndpoint.State.ACTIVE)
                        .ifPresent(
                                endpoint -> endpoints.save(endpoint.in(WebhookEndpoint.State.GONE, clock.instant())));
            }
            return null;
        });
    }
}
