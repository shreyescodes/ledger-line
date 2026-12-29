package dev.ledgerline.notification;

import static dev.ledgerline.notification.Merchant.json;
import static dev.ledgerline.notification.Merchant.path;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.testsupport.events.EventSchemas;
import dev.ledgerline.testsupport.events.TopicReader;
import dev.ledgerline.testsupport.trace.RecordedSpans;
import dev.ledgerline.testsupport.webhook.WebhookReceiver;
import dev.ledgerline.testsupport.webhook.WebhookReceiver.Received;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** From a payment event in Kafka to the merchant's server, which can be slow, broken or gone (ADR-0035). */
@NotificationIntegrationTest
class WebhookDeliveryIntegrationTest {

    /** The first attempt and three retries, see {@link NotificationIntegrationTest}. */
    private static final int ATTEMPTS = 4;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private KafkaContainer broker;

    @Autowired
    private RecordedSpans spans;

    @LocalServerPort
    private int port;

    @AutoClose
    private final WebhookReceiver receiver = new WebhookReceiver();

    private final UUID customer = UUID.randomUUID();
    private Merchant merchant;

    @BeforeEach
    void open() {
        merchant = new Merchant(port);
    }

    @Test
    void aMerchantHearsAboutItsPayment() {
        JsonNode endpoint = merchant.register(receiver.url("/hooks"));
        UUID event = UUID.randomUUID();

        publish(completed(event, customer, merchant.account));

        Received webhook = awaitOne("/hooks");
        assertThat(webhook.id()).isEqualTo(event.toString());
        assertThat(webhook.isSignedWith(secretOf(endpoint))).isTrue();
        assertThat(webhook.body()).isEqualTo("""
                {"type":"payment.completed","timestamp":"2026-12-28T09:30:00Z","data":{"accountId":"%s",\
                "role":"PAYEE","paymentId":"0199c1f2-7a10-7000-8000-0000000000e3","paymentType":"PAYMENT",\
                "amount":40000,"currency":"INR","reference":"order_1042"}}""".formatted(merchant.account));
        assertThat(awaitDelivery(endpoint, "DELIVERED").get("lastAnswer").asString())
                .isEqualTo("204");
    }

    /** The event has the customer's wallet, the fee and the ledger transaction. None of it leaves the company. */
    @Test
    void nothingAboutTheOtherSideIsSent() {
        var _ = merchant.register(receiver.url("/merchant"));
        var _ = json(merchant.register(customer, receiver.url("/customer")));

        publish(completed(UUID.randomUUID(), customer, merchant.account));

        assertThat(awaitOne("/merchant").body())
                .contains("\"role\":\"PAYEE\"", merchant.account.toString())
                .doesNotContain(customer.toString(), "fee", "transactionId", merchant.tenant.toString());
        assertThat(awaitOne("/customer").body())
                .contains("\"role\":\"PAYER\"", customer.toString())
                .doesNotContain(merchant.account.toString(), "fee", "transactionId");
    }

    @Test
    void aMerchantHearsAboutItsCollectRequest() {
        var _ = merchant.register(receiver.url("/hooks"));

        publish(event("payment.collect.changed", UUID.randomUUID(), """
                {"collectRequestId":"0199c1f2-7a10-7000-8000-0000000000c1","status":"DECLINED",\
                "payerAccountId":"%s","payeeAccountId":"%s","amount":40000,"currency":"INR",\
                "expiresAt":"2026-12-28T10:00:00Z"}""".formatted(customer, merchant.account)));

        assertThat(awaitOne("/hooks").body())
                .contains(
                        "\"type\":\"payment.collect.changed\"",
                        "\"status\":\"DECLINED\"",
                        "\"expiresAt\":\"2026-12-28T10:00:00Z\"")
                .doesNotContain("paymentId", "null", customer.toString());
    }

    @Test
    void theSameEventFiveTimesIsOneWebhook() {
        var _ = merchant.register(receiver.url("/hooks"));
        String event = completed(UUID.randomUUID(), customer, merchant.account);
        for (int i = 0; i < 5; i++) {
            publish(event);
        }
        UUID last = UUID.randomUUID();
        publish(completed(last, customer, merchant.account));

        await().untilAsserted(() -> assertThat(ids("/hooks")).contains(last.toString()));
        assertThat(receiver.at("/hooks")).hasSize(2);
    }

    @Test
    void nobodyElseHearsAboutIt() {
        var _ = merchant.register(receiver.url("/hooks"));
        Merchant otherTenant = new Merchant(port);
        var _ = json(otherTenant.register(merchant.account, receiver.url("/other-tenant")));
        var _ = json(merchant.register(UUID.randomUUID(), receiver.url("/other-account")));

        publish(completed(UUID.randomUUID(), customer, merchant.account));

        var _ = awaitOne("/hooks");
        assertThat(receiver.all()).hasSize(1);
    }

    /** What makes a repeat recognisable stays the same. The time is new, or receivers would think it is old. */
    @Test
    void aFailedWebhookComesAgainWithTheSameIdAndBody() {
        JsonNode endpoint = merchant.register(receiver.url("/hooks"));
        AtomicInteger calls = new AtomicInteger();
        receiver.answer(_ -> calls.incrementAndGet() < 3 ? 500 : 200);

        publish(completed(UUID.randomUUID(), customer, merchant.account));

        JsonNode delivery = awaitDelivery(endpoint, "DELIVERED");
        List<Received> received = receiver.at("/hooks");
        assertThat(received).hasSize(3);
        assertThat(received)
                .extracting(Received::id)
                .containsOnly(received.getFirst().id());
        assertThat(received)
                .extracting(Received::body)
                .containsOnly(received.getFirst().body());
        assertThat(received).allMatch(webhook -> webhook.isSignedWith(secretOf(endpoint)));
        assertThat(delivery.get("attempts").asInt()).isEqualTo(3);
        assertThat(delivery.get("lastAnswer").asString()).isEqualTo("200");
    }

    /** The request that paid, the event and every attempt to announce it can be looked at together. */
    @Test
    void allAttemptsAreInTheTraceOfThePayment() {
        String trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-00f067aa0ba902b7-01";
        JsonNode endpoint = merchant.register(receiver.url("/hooks"));
        AtomicInteger calls = new AtomicInteger();
        receiver.answer(_ -> calls.incrementAndGet() < 3 ? 500 : 200);

        ProducerRecord<String, String> message = new ProducerRecord<>(
                EventTopics.PAYMENT, "key", completed(UUID.randomUUID(), customer, merchant.account));
        message.headers().add("traceparent", trace.getBytes(StandardCharsets.US_ASCII));
        kafka.send(message).join();

        var _ = awaitDelivery(endpoint, "DELIVERED");
        await().untilAsserted(() -> assertThat(spans.namesIn(trace))
                .hasSize(4)
                .contains("payment.events process")
                .filteredOn("webhook.attempt"::equals)
                .hasSize(3));
    }

    @Test
    void whatIsGivenUpCanBeSentAgain() {
        JsonNode endpoint = merchant.register(receiver.url("/hooks"));
        receiver.answer(_ -> 503);
        publish(completed(UUID.randomUUID(), customer, merchant.account));

        JsonNode dead = awaitDelivery(endpoint, "DEAD");
        assertThat(dead.get("attempts").asInt()).isEqualTo(ATTEMPTS);
        assertThat(dead.get("lastAnswer").asString()).isEqualTo("503");
        assertThat(dead.get("nextAttemptAt").isNull()).isTrue();
        assertThat(receiver.at("/hooks")).hasSize(ATTEMPTS);

        receiver.answer(_ -> 200);
        HttpResponse<String> answer =
                merchant.post(path(endpoint) + "/deliveries/" + dead.get("id").asString() + "/send-again", "");

        assertThat(answer.statusCode()).isEqualTo(202);
        var _ = awaitDelivery(endpoint, "DELIVERED");
        assertThat(new HashSet<>(ids("/hooks"))).as("still the same webhook").hasSize(1);
    }

    @Test
    void aReceiverThatIsGoneIsLeftAloneUntilTheMerchantEnablesIt() throws Exception {
        JsonNode endpoint = merchant.register(receiver.url("/hooks"));
        receiver.answer(_ -> 410);
        publish(completed(UUID.randomUUID(), customer, merchant.account));
        await().untilAsserted(() -> assertThat(status(endpoint)).isEqualTo("GONE"));

        receiver.answer(_ -> 200);
        publish(completed(UUID.randomUUID(), customer, merchant.account));
        await().untilAsserted(() -> assertThat(deliveries(endpoint, "PENDING")).hasSize(2));
        Thread.sleep(500); // longer than the pause before the first retry
        assertThat(receiver.at("/hooks")).as("nothing more was sent").hasSize(1);

        assertThat(json(merchant.post(path(endpoint) + "/enable", ""))
                        .get("status")
                        .asString())
                .isEqualTo("ACTIVE");
        await().untilAsserted(
                        () -> assertThat(deliveries(endpoint, "DELIVERED")).hasSize(2));
    }

    @Test
    void aRemovedEndpointGetsNothingMore() {
        JsonNode endpoint = merchant.register(receiver.url("/removed"));
        var _ = merchant.register(receiver.url("/hooks"));
        assertThat(merchant.delete(path(endpoint)).statusCode()).isEqualTo(204);

        publish(completed(UUID.randomUUID(), customer, merchant.account));

        var _ = awaitOne("/hooks");
        assertThat(receiver.at("/removed")).isEmpty();
    }

    @Test
    void whileTheSecretIsReplacedBothSignaturesAreSent() {
        JsonNode endpoint = merchant.register(receiver.url("/hooks"));
        String older = secretOf(endpoint);
        String newer = secretOf(json(merchant.post(path(endpoint) + "/secret", "")));

        publish(completed(UUID.randomUUID(), customer, merchant.account));

        Received webhook = awaitOne("/hooks");
        assertThat(webhook.isSignedWith(older)).isTrue();
        assertThat(webhook.isSignedWith(newer)).isTrue();
    }

    /** One merchant's server hangs with a long queue behind it. The others must not notice. */
    @Test
    void aReceiverThatHangsDoesNotHoldUpTheOthers() {
        var _ = merchant.register(receiver.url("/hangs"));
        Merchant other = new Merchant(port, merchant.tenant);
        var _ = other.register(receiver.url("/works"));
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger hanging = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        receiver.answer(webhook -> {
            if (webhook.path().equals("/hangs")) {
                most.accumulateAndGet(hanging.incrementAndGet(), Math::max);
                awaitQuietly(release);
                hanging.decrementAndGet();
            }
            return 200;
        });
        try {
            for (int i = 0; i < 100; i++) {
                publish(completed(UUID.randomUUID(), customer, merchant.account));
            }
            await().untilAsserted(() -> assertThat(hanging).hasPositiveValue());

            for (int i = 0; i < 20; i++) {
                publish(completed(UUID.randomUUID(), customer, other.account));
            }
            await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(receiver.at("/works")).hasSize(20));
            assertThat(most.get()).as("webhooks on their way to it at once").isLessThan(20);
        } finally {
            release.countDown();
        }
        await().untilAsserted(() -> assertThat(new HashSet<>(ids("/hangs"))).hasSize(100));
    }

    /** The consumer's side of the contract: it can read every payment event the schemas document. */
    @Test
    void everyDocumentedEventCanBeReadAndGarbageIsSetAside() {
        for (EventSchemas.Released schema : EventSchemas.all()) {
            schema.examples().forEach(this::publish);
        }
        var _ = merchant.register(receiver.url("/hooks"));
        String good = completed(UUID.randomUUID(), customer, merchant.account);
        String marker = "\"amount\":40000";
        Set<String> garbage = Set.of(
                "not json",
                good.replace("\"version\":1", "\"version\":2"),
                good.replace(marker, "\"amount\":0"),
                good.replace("\"paymentId\"", "\"payment\""));
        garbage.forEach(this::publish);
        publish(good);

        var _ = awaitOne("/hooks");
        await().untilAsserted(() ->
                assertThat(sentTo("payment.events-notification-dlt")).containsExactlyInAnyOrderElementsOf(garbage));
        assertThat(sentTo("payment.events-notification-retry-0")).isEmpty();
    }

    @Test
    void deliveriesCanBePagedThroughAndOthersCanNotSeeThem() {
        JsonNode endpoint = merchant.register(receiver.url("/hooks"));
        for (int i = 0; i < 5; i++) {
            publish(completed(UUID.randomUUID(), customer, merchant.account));
        }
        await().untilAsserted(
                        () -> assertThat(deliveries(endpoint, "DELIVERED")).hasSize(5));

        List<String> paged = new ArrayList<>();
        String after = "";
        for (int page = 0; page < 3; page++) {
            for (JsonNode delivery : json(merchant.get(path(endpoint) + "/deliveries?limit=2" + after))
                    .get("items")) {
                paged.add(delivery.get("id").asString());
            }
            after = "&after=" + paged.getLast();
        }
        assertThat(paged).hasSize(5).doesNotHaveDuplicates().isSorted();

        Merchant stranger = new Merchant(port);
        assertThat(stranger.get(path(endpoint) + "/deliveries").statusCode()).isEqualTo(404);
        assertThat(stranger.post(path(endpoint) + "/deliveries/" + paged.getFirst() + "/send-again", "")
                        .statusCode())
                .isEqualTo(404);
        assertThat(merchant.post(path(endpoint) + "/deliveries/" + UUID.randomUUID() + "/send-again", "")
                        .statusCode())
                .isEqualTo(404);
    }

    private Received awaitOne(String path) {
        await().untilAsserted(() -> assertThat(receiver.at(path)).isNotEmpty());
        assertThat(receiver.at(path)).hasSize(1);
        return receiver.at(path).getFirst();
    }

    /** Waits until the endpoint's only delivery is in this state. */
    private JsonNode awaitDelivery(JsonNode endpoint, String status) {
        await().untilAsserted(() -> assertThat(deliveries(endpoint, status)).hasSize(1));
        return deliveries(endpoint, status).getFirst();
    }

    private List<JsonNode> deliveries(JsonNode endpoint, String status) {
        List<JsonNode> deliveries = new ArrayList<>();
        json(merchant.get(path(endpoint) + "/deliveries?status=" + status))
                .get("items")
                .forEach(deliveries::add);
        return deliveries;
    }

    private String status(JsonNode endpoint) {
        return json(merchant.get(path(endpoint))).get("status").asString();
    }

    private List<String> ids(String path) {
        return receiver.at(path).stream().map(Received::id).toList();
    }

    private static String secretOf(JsonNode endpoint) {
        return endpoint.get("secret").asString();
    }

    private List<String> sentTo(String topic) {
        return TopicReader.readAll(broker.getBootstrapServers(), topic).stream()
                .map(ConsumerRecord::value)
                .toList();
    }

    private void publish(String event) {
        var _ = kafka.send(EventTopics.PAYMENT, customer.toString(), event).join();
    }

    /** As payment-service publishes it, with everything that merchants don't get to see. */
    private String completed(UUID id, UUID payer, UUID payee) {
        return event("payment.completed", id, """
                {"paymentId":"0199c1f2-7a10-7000-8000-0000000000e3","paymentType":"PAYMENT",\
                "payerAccountId":"%s","payeeAccountId":"%s","amount":40000,"fee":800,"currency":"INR",\
                "reference":"order_1042","transactionId":"0199c1f2-7a10-7000-8000-0000000000f2"}""".formatted(payer, payee));
    }

    private String event(String type, UUID id, String data) {
        String event = """
                {"id":"%s","type":"%s","version":1,"tenantId":"%s","key":"%s",\
                "occurredAt":"2026-12-28T09:30:00Z","data":%s}""".formatted(id, type, merchant.tenant, customer, data);
        assertThat(JsonMapper.shared().readTree(event).isObject()).isTrue();
        return event;
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
