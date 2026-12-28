package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import dev.ledgerline.testsupport.webhook.WebhookReceiver;
import dev.ledgerline.testsupport.webhook.WebhookReceiver.Received;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Stage 5b acceptance: killing notification-service while merchants' servers keep failing loses no
 * webhook, and every repeat can be recognised.
 *
 * <p>The test plays payment-service and the merchants. It publishes payment events and kills
 * notification-service with SIGKILL, again and again, each time while several webhooks are on their
 * way. At first the merchants' servers refuse everything, then half of it. In the end every merchant
 * must have accepted a webhook for each of its payments.
 */
@RequiresDocker
class WebhookCrashTest {

    private static final int MERCHANTS = 3;
    private static final int EVENTS_PER_ROUND = 60;
    private static final int KILLS = 4;
    /** So many must be on their way when a kill strikes. */
    private static final int UNDER_WAY = 5;

    private final Infrastructure infrastructure = new Infrastructure(getClass());
    private final WebhookReceiver receiver = new WebhookReceiver();
    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID tenant = UUID.randomUUID();

    /** Payment events that were published, each with the path of the merchant that must hear about it. */
    private final Map<String, String> published = new HashMap<>();
    /** Ids of the webhooks that a merchant answered with 200, once for each time it did. */
    private final List<String> accepted = new CopyOnWriteArrayList<>();

    private final AtomicInteger underWay = new AtomicInteger();

    private ServiceProcess notifications;
    private KafkaProducer<String, String> producer;

    @BeforeEach
    void start() throws Exception {
        infrastructure.start();
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", infrastructure.kafka()))) {
            admin.createTopics(List.of(new NewTopic(EventTopics.PAYMENT, 3, (short) 1)))
                    .all()
                    .get();
        }
        producer = new KafkaProducer<>(
                Map.of("bootstrap.servers", infrastructure.kafka()), new StringSerializer(), new StringSerializer());
        notifications = infrastructure
                .service("notification-service", "notification")
                .with("notification.webhooks.key", "e2e-only-key-for-webhook-secrets")
                .with("notification.webhooks.allow-any-target", "true")
                .with("notification.webhooks.timeout", "PT2S")
                .with("notification.webhooks.lease", "PT4S")
                // Enough attempts that nothing is given up while the merchants' servers are down.
                .with("notification.webhooks.retries", String.join(",", Collections.nCopies(100, "PT0.5S")))
                .with("spring.kafka.consumer.properties.session.timeout.ms", "6000")
                .with("spring.kafka.consumer.properties.heartbeat.interval.ms", "2000");
        notifications.start();
    }

    @AfterEach
    void stop() {
        if (producer != null) {
            producer.close(Duration.ZERO);
        }
        if (notifications != null) {
            notifications.close();
        }
        receiver.close();
        http.close();
        infrastructure.close();
    }

    @Test
    void killingTheServiceWhileReceiversFailLosesNoWebhook() throws Exception {
        ApiClient api = new ApiClient(notifications, http, tenant);
        Map<String, String> secrets = new HashMap<>();
        List<UUID> accounts = new ArrayList<>();
        for (int i = 0; i < MERCHANTS; i++) {
            UUID account = UUID.randomUUID();
            JsonNode endpoint = api.post("/v1/webhook-endpoints", """
                    {"accountId":"%s","url":"%s"}""".formatted(account, receiver.url("/" + account)));
            secrets.put("/" + account, endpoint.get("secret").asString());
            accounts.add(account);
        }

        List<Integer> underWayAtKill = new ArrayList<>();
        for (int kill = 1; kill <= KILLS; kill++) {
            // Down for the first two kills, unreliable for the others. The answer takes a while, so a
            // kill finds webhooks whose fate the service will never hear about.
            int percentAccepted = kill <= 2 ? 0 : 50;
            receiver.answer(webhook -> slowly(webhook, percentAccepted));
            publish(accounts);
            await().atMost(Duration.ofMinutes(1))
                    .pollInterval(Duration.ofMillis(5))
                    .until(() -> underWay.get() >= UNDER_WAY);
            underWayAtKill.add(underWay.get());
            notifications.kill();
            notifications.launch();
            notifications.awaitReady();
        }
        receiver.answer(webhook -> slowly(webhook, 100));
        await().atMost(Duration.ofMinutes(2))
                .untilAsserted(() -> assertThat(new HashSet<>(accepted)).containsAll(published.keySet()));
        JdbcTemplate database = infrastructure.database("notification");
        await().atMost(Duration.ofMinutes(1)).until(() -> count(database, "state <> 'DELIVERED'") == 0);

        List<Received> all = receiver.all();
        int repeats = accepted.size() - new HashSet<>(accepted).size();
        System.out.printf(
                "WEBHOOKS notification-service killed %d times, with %s webhooks on their way%n",
                KILLS, underWayAtKill);
        System.out.printf(
                "WEBHOOKS %d payments of %d merchants: %d requests sent, %d accepted, %d of them repeats%n",
                published.size(), MERCHANTS, all.size(), accepted.size(), repeats);

        assertThat(count(database, "true")).as("one delivery for each payment").isEqualTo(published.size());
        assertThat(new HashSet<>(accepted)).isEqualTo(published.keySet());
        Map<String, String> bodies = new HashMap<>();
        for (Received webhook : all) {
            assertThat(webhook.path()).as("whose payment it is").isEqualTo(published.get(webhook.id()));
            assertThat(webhook.isSignedWith(secrets.get(webhook.path())))
                    .as("signature, also after a restart")
                    .isTrue();
            String first = bodies.putIfAbsent(webhook.id(), webhook.body());
            assertThat(webhook.body()).as("the same body every time").isEqualTo(first == null ? webhook.body() : first);
        }
        assertThat(repeats)
                .as("a kill hit between an answer and saving it, or else this run proved nothing")
                .isPositive();
    }

    private int slowly(Received webhook, int percentAccepted) {
        underWay.incrementAndGet();
        try {
            Thread.sleep(150);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            underWay.decrementAndGet();
        }
        // The same webhook can be refused now and accepted later.
        if (Math.floorMod(webhook.id().hashCode() + webhook.timestamp().hashCode(), 100) >= percentAccepted) {
            return 503;
        }
        accepted.add(webhook.id());
        return 200;
    }

    private void publish(List<UUID> accounts) {
        for (int i = 0; i < EVENTS_PER_ROUND; i++) {
            UUID account = accounts.get(i % accounts.size());
            UUID id = UUID.randomUUID();
            UUID payment = UUID.randomUUID();
            published.put(id.toString(), "/" + account);
            var _ = producer.send(new ProducerRecord<>(EventTopics.PAYMENT, payment.toString(), """
                    {"id":"%s","type":"payment.completed","version":1,"tenantId":"%s","key":"%s",\
                    "occurredAt":"2026-12-28T09:30:00Z","data":{"paymentId":"%s","paymentType":"PAYMENT",\
                    "payeeAccountId":"%s","amount":40000,"fee":800,"currency":"INR",\
                    "transactionId":"%s"}}""".formatted(
                            id, tenant, payment, payment, account, UUID.randomUUID())));
        }
        producer.flush();
    }

    private static long count(JdbcTemplate database, String condition) {
        return database.queryForObject("SELECT count(*) FROM webhook_delivery WHERE " + condition, Long.class);
    }
}
