package dev.ledgerline.notification;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.notification.application.DeliveryStore;
import dev.ledgerline.notification.application.DeliveryStore.Due;
import dev.ledgerline.notification.application.EndpointStore;
import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import dev.ledgerline.notification.domain.WebhookEndpoint;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * How instances of the service share the work. The deliveries here are due in a year, and the test
 * claims as if it were later than that, so the service's own job doesn't touch them.
 */
@NotificationIntegrationTest
class DeliveryClaimIntegrationTest {

    private static final Instant DUE = Instant.now().plus(Duration.ofDays(365));
    private static final Instant LATER = DUE.plus(Duration.ofDays(1));
    private static final Instant LEASE_END = LATER.plus(Duration.ofMinutes(1));

    @Autowired
    private EndpointStore endpoints;

    @Autowired
    private DeliveryStore deliveries;

    private final UUID tenant = UUID.randomUUID();

    @Test
    void instancesNeverGetTheSameDelivery() throws Exception {
        Set<UUID> all = new HashSet<>();
        for (int i = 0; i < 4; i++) {
            all.addAll(queue(endpoint(), 50));
        }

        List<Future<List<UUID>>> instances = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
            for (int i = 0; i < 8; i++) {
                instances.add(pool.submit(() -> {
                    List<UUID> taken = new ArrayList<>();
                    List<UUID> batch;
                    do {
                        batch = claim(LATER, 5, 7, Set.of());
                        taken.addAll(batch);
                    } while (!batch.isEmpty());
                    return taken;
                }));
            }
        }

        List<UUID> taken = new ArrayList<>();
        for (Future<List<UUID>> instance : instances) {
            taken.addAll(instance.get());
        }
        taken.retainAll(all); // other tests may have left something behind
        assertThat(taken).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(all);
    }

    @Test
    void aLongQueueDoesNotHideTheOthers() {
        List<UUID> queue = queue(endpoint(), 100);
        List<UUID> single = queue(endpoint(), 1);

        List<UUID> claimed = claim(LATER, 10, 1_000, Set.of());

        assertThat(claimed).containsAll(single);
        assertThat(claimed.stream().filter(queue::contains)).hasSize(10);
    }

    @Test
    void whatACrashLeftBehindIsDueAgainWhenTheLeaseEnds() {
        List<UUID> one = queue(endpoint(), 1);
        assertThat(claim(LATER, 10, 1_000, Set.of())).containsAll(one);

        assertThat(claim(LEASE_END.minusMillis(1), 10, 1_000, Set.of())).doesNotContainAnyElementsOf(one);
        assertThat(claim(LEASE_END, 10, 1_000, Set.of())).containsAll(one);
    }

    @Test
    void endpointsThatAreBusyOrGoneAreLeftOut() {
        WebhookEndpoint busy = endpoint();
        WebhookEndpoint gone = endpoint();
        List<UUID> waiting = new ArrayList<>(queue(busy, 1));
        waiting.addAll(queue(gone, 1));
        TenantScope.run(tenant, () -> endpoints.save(gone.in(WebhookEndpoint.State.GONE, Instant.now())));

        assertThat(claim(LATER, 10, 1_000, Set.of(busy.id(), UUID.randomUUID())))
                .doesNotContainAnyElementsOf(waiting);
    }

    @Test
    void oldDeliveriesAreForgotten() {
        WebhookEndpoint endpoint = endpoint();
        Instant longAgo = Instant.parse("2020-01-01T00:00:00Z");
        UUID old = add(endpoint, longAgo);
        UUID recent = add(endpoint, Instant.now());

        int forgotten = deliveries.forget(longAgo.plusSeconds(1), 1_000);

        assertThat(forgotten).isEqualTo(1);
        assertThat(TenantScope.<List<WebhookDelivery>, RuntimeException>call(
                        tenant, () -> deliveries.of(tenant, endpoint.id(), null, null, 10)))
                .extracting(WebhookDelivery::id)
                .containsExactly(recent)
                .doesNotContain(old);
    }

    private List<UUID> claim(Instant now, int perEndpoint, int limit, Set<UUID> except) {
        List<Due> due = deliveries.claim(now, LEASE_END, perEndpoint, limit, except);
        assertThat(due)
                .allMatch(one -> one.delivery().endpoint().equals(one.endpoint().id())
                        && one.delivery().tenant().equals(one.endpoint().tenant()));
        return due.stream().map(one -> one.delivery().id()).toList();
    }

    private WebhookEndpoint endpoint() {
        WebhookEndpoint endpoint = WebhookEndpoint.create(
                UUID.randomUUID(), tenant, UUID.randomUUID(), URI.create("https://shop.example/"), Instant.now());
        TenantScope.run(tenant, () -> assertThat(endpoints.insert(endpoint)).isTrue());
        return endpoint;
    }

    private List<UUID> queue(WebhookEndpoint endpoint, int count) {
        List<UUID> queued = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            queued.add(add(endpoint, Instant.now()));
        }
        return queued;
    }

    private UUID add(WebhookEndpoint endpoint, Instant createdAt) {
        UUID id = UUID.randomUUID();
        TenantScope.run(
                tenant,
                () -> deliveries.add(new WebhookDelivery(
                        id,
                        tenant,
                        endpoint.id(),
                        UUID.randomUUID(),
                        "payment.completed",
                        "{}",
                        createdAt,
                        State.PENDING,
                        createdAt,
                        0,
                        DUE,
                        null)));
        return id;
    }
}
