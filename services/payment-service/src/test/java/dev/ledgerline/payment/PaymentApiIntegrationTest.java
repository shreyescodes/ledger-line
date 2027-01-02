package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.START;
import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.payment.Shop.json;
import static dev.ledgerline.payment.Shop.status;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.payment.application.RequestStore;
import dev.ledgerline.payment.application.WebhookEvents;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.token.TokenIssuer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/** The public API: idempotency keys (I6, ADR-0023), refunds (I16) and what clients can see. */
@PaymentIntegrationTest
class PaymentApiIntegrationTest {

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private MovableClock clock;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    private RequestStore requests;

    @Autowired
    private WebhookEvents webhooks;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    private Shop shop;

    @BeforeEach
    void open() {
        behaveAgain();
        ledger.clearFault();
        shop = new Shop(ledger, port);
    }

    @AfterEach
    void behaveAgain() {
        psp.behave();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    // --- idempotency ---

    @Test
    void recentPaymentsArePagedWithoutShowingAnotherTenant() {
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            expected.add(id(shop.pay("P2P", shop.alice, shop.bob, 100)).toString());
        }
        expected.sort(java.util.Comparator.reverseOrder());
        Shop other = new Shop(ledger, port);
        other.pay("P2P", other.alice, other.bob, 100);

        var first = json(shop.get("/v1/payments/recent?limit=2"));
        assertThat(first.get("items").size()).isEqualTo(2);
        assertThat(first.get("items").get(0).get("id").asString()).isEqualTo(expected.get(0));
        assertThat(first.get("items").get(1).get("id").asString()).isEqualTo(expected.get(1));
        String cursor = first.get("nextCursor").asString();
        assertThat(cursor).isEqualTo(expected.get(1));
        var second = json(shop.get("/v1/payments/recent?limit=2&before=" + cursor));
        assertThat(second.get("items").size()).isEqualTo(1);
        assertThat(second.get("items").get(0).get("id").asString()).isEqualTo(expected.get(2));
        assertThat(second.get("nextCursor").isNull()).isTrue();
    }

    @Test
    void recentPaymentsCanBeOfOneStatus() {
        UUID completed = id(shop.pay("P2P", shop.alice, shop.bob, 100));
        UUID tooMuch = id(shop.pay("P2P", shop.alice, shop.bob, Shop.START));
        UUID alsoTooMuch = id(shop.pay("P2P", shop.alice, shop.bob, Shop.START));

        assertThat(recent("status=COMPLETED")).containsExactly(completed.toString());
        assertThat(recent("status=FAILED")).containsExactly(alsoTooMuch.toString(), tooMuch.toString());
        assertThat(recent("status=FAILED&before=" + alsoTooMuch)).containsExactly(tooMuch.toString());
        assertThat(recent("status=PENDING_PSP")).isEmpty();
        assertThat(shop.get("/v1/payments/recent?status=LOST").statusCode()).isEqualTo(400);
    }

    private List<String> recent(String query) {
        List<String> ids = new ArrayList<>();
        json(shop.get("/v1/payments/recent?" + query))
                .get("items")
                .forEach(payment -> ids.add(payment.get("id").asString()));
        return ids;
    }

    @Test
    void recentPaymentsRequireTheReadScope() throws Exception {
        String token = TokenIssuer.shared()
                .token("payment-service")
                .tenant(shop.tenant.value())
                .scopes("payments:write")
                .bearer();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/payments/recent"))
                .header("Authorization", token)
                .build();
        assertThat(HttpClient.newHttpClient()
                        .send(request, HttpResponse.BodyHandlers.ofString())
                        .statusCode())
                .isEqualTo(403);
    }

    @Test
    void aRetryGetsTheSameAnswerAndPaysOnce() {
        String key = Shop.newKey();
        String body = Shop.body("P2P", shop.alice, shop.bob, 1_000);

        HttpResponse<String> first = shop.post("/v1/payments", key, body);
        HttpResponse<String> retry = shop.post("/v1/payments", key, body.replace("\n", " ") + " ");

        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(first.headers().firstValue("Location")).contains("/v1/payments/" + id(json(first)));
        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(retry.headers().firstValue("Location"))
                .isEqualTo(first.headers().firstValue("Location"));
        assertThat(first.headers().firstValue("Idempotency-Replayed")).isEmpty();
        assertThat(retry.headers().firstValue("Idempotency-Replayed")).contains("true");
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 1_000);
    }

    /** Same key, same response (I6), even if the payment has moved on. GET tells the news. */
    @Test
    void theFirstAnswerStaysTheAnswer() {
        breakers.circuitBreaker("psp-submit").transitionToForcedOpenState();
        String key = Shop.newKey();
        String body = Shop.body("P2P", shop.alice, shop.bob, 1_000);
        HttpResponse<String> first = shop.post("/v1/payments", key, body);
        assertThat(first.statusCode()).isEqualTo(202);

        behaveAgain();
        shop.awaitStatus(id(json(first)), "COMPLETED");
        HttpResponse<String> retry = shop.post("/v1/payments", key, body);

        assertThat(retry.statusCode()).isEqualTo(202);
        assertThat(retry.body()).isEqualTo(first.body());
    }

    @Test
    void manyAtOnceWithTheSameKeyPayOnceAndAllGetTheSameAnswer() throws Exception {
        String key = Shop.newKey();
        String body = Shop.body("P2P", shop.alice, shop.bob, 1_000);

        List<HttpResponse<String>> answers = together(20, _ -> shop.post("/v1/payments", key, body));

        assertThat(answers).extracting(HttpResponse::statusCode).containsOnly(201);
        assertThat(answers.stream().map(HttpResponse::body).distinct()).hasSize(1);
        assertThat(answers)
                .filteredOn(answer ->
                        answer.headers().firstValue("Idempotency-Replayed").isEmpty())
                .hasSize(1);
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 1_000);
    }

    /** We died after saving the payment and before answering. The retry has to find it. */
    @Test
    void aRetryAfterALostAnswerFindsThePayment() {
        String key = Shop.newKey();
        String body = Shop.body("P2P", shop.alice, shop.bob, 1_000);
        UUID payment = id(json(shop.post("/v1/payments", key, body)));
        jdbc.update(
                "UPDATE payment_request SET response_status = NULL, response_location = NULL, response_body = NULL"
                        + " WHERE key = ?",
                key);

        HttpResponse<String> retry = shop.post("/v1/payments", key, body);

        assertThat(retry.statusCode()).isEqualTo(201);
        assertThat(id(json(retry))).isEqualTo(payment);
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 1_000);
    }

    @Test
    void aKeyBelongsToOneRequestOfOneTenant() {
        String key = Shop.newKey();
        shop.post("/v1/payments", key, Shop.body("P2P", shop.alice, shop.bob, 1_000));

        HttpResponse<String> reused = shop.post("/v1/payments", key, Shop.body("P2P", shop.alice, shop.bob, 2_000));
        Shop other = new Shop(ledger, port);
        HttpResponse<String> elsewhere =
                other.post("/v1/payments", key, Shop.body("P2P", other.alice, other.bob, 1_000));

        assertProblem(reused, 422, "idempotency-key-reused");
        assertThat(elsewhere.statusCode()).isEqualTo(201);
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 1_000);
    }

    @Test
    void oldKeysAndEventsAreForgotten() {
        shop.pay("P2P", shop.alice, shop.bob, 1_000);
        UUID event = UUID.randomUUID();
        String webhook = PspWebhooks.updated(event, UUID.randomUUID(), "DECLINED", 1);
        assertThat(shop.webhook(PspWebhooks.sign(webhook, clock), webhook)).isEqualTo(204);

        assertThat(requests.deleteOlderThan(clock.instant().minus(Duration.ofDays(3650)), 10))
                .isZero();
        while (requests.deleteOlderThan(clock.instant(), 10) > 0) {
            // in small batches
        }
        while (webhooks.deleteOlderThan(clock.instant(), 10) > 0) {
            // in small batches
        }

        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM payment_request WHERE tenant_id = ?", Integer.class, shop.tenant.value()))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM webhook_event WHERE id = ?", Integer.class, event))
                .isZero();
    }

    // --- refunds ---

    @Test
    void aRefundGoesBackToThePayer() {
        UUID payment = id(shop.pay("PAYMENT", shop.alice, shop.chai, 40_000));

        HttpResponse<String> response = shop.refund(payment, Shop.newKey(), 15_000);

        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(status(json(response))).isEqualTo("COMPLETED");
        assertThat(json(response).get("refundOf").asString()).isEqualTo(payment.toString());
        assertThat(ledger.balance(shop.alice)).isEqualTo(START - 40_000 + 15_000);
        assertThat(ledger.balance(shop.chai)).as("the fee isn't returned").isEqualTo(START + 39_200 - 15_000);
        assertThat(json(shop.get(payment)).get("refundedAmount").asLong()).isEqualTo(15_000);
    }

    /** Invariant I16, under the only conditions where it is hard. */
    @RepeatedTest(5)
    void refundsAtTheSameTimeNeverExceedThePayment() throws Exception {
        UUID payment = id(shop.pay("PAYMENT", shop.alice, shop.chai, 10_000));

        List<HttpResponse<String>> answers = together(20, _ -> shop.refund(payment, Shop.newKey(), 1_500));

        assertThat(answers)
                .filteredOn(answer -> answer.statusCode() == 201)
                .as("six times 1500 fits into 10000")
                .hasSize(6);
        assertThat(answers)
                .filteredOn(answer -> answer.statusCode() != 201)
                .allSatisfy(answer -> assertProblem(answer, 422, "refund-too-large"));
        assertThat(ledger.balance(shop.alice)).isEqualTo(START - 10_000 + 9_000);
    }

    @Test
    void aRefundThatFailedDoesNotCount() {
        UUID payment = id(shop.pay("PAYMENT", shop.alice, shop.chai, 10_000));
        psp.onSubmit(order -> psp.execute(order, "DECLINED"));
        assertThat(status(json(shop.refund(payment, Shop.newKey(), 10_000)))).isEqualTo("COMPENSATED");
        psp.behave();

        assertThat(status(json(shop.refund(payment, Shop.newKey(), 10_000)))).isEqualTo("COMPLETED");
    }

    /** The client has been told no. A late retry must not turn that into a yes. */
    @Test
    void aRefusedRefundStaysRefused() {
        UUID payment = id(shop.pay("PAYMENT", shop.alice, shop.chai, 10_000));
        breakers.circuitBreaker("psp-submit").transitionToForcedOpenState();
        UUID pending = id(json(shop.refund(payment, Shop.newKey(), 10_000)));
        String key = Shop.newKey();
        HttpResponse<String> refused = shop.refund(payment, key, 10_000);
        assertProblem(refused, 422, "refund-too-large");

        clock.advance(Duration.ofHours(24));
        shop.awaitStatus(pending, "COMPENSATED");
        behaveAgain();

        HttpResponse<String> retry = shop.refund(payment, key, 10_000);
        assertThat(retry.body()).isEqualTo(refused.body());
        assertThat(retry.headers().firstValue("Idempotency-Replayed")).contains("true");
        assertThat(shop.refund(payment, Shop.newKey(), 10_000).statusCode()).isEqualTo(201);
    }

    @Test
    void onlyFinishedMerchantPaymentsCanBeRefunded() {
        UUID transfer = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        UUID payment = id(shop.pay("PAYMENT", shop.alice, shop.chai, 1_000));
        UUID refund = id(json(shop.refund(payment, Shop.newKey(), 500)));
        UUID failed = id(shop.pay("PAYMENT", shop.alice, shop.chai, START * 2));

        assertProblem(shop.refund(transfer, Shop.newKey(), 1), 422, "not-refundable");
        assertProblem(shop.refund(refund, Shop.newKey(), 1), 422, "not-refundable");
        assertProblem(shop.refund(failed, Shop.newKey(), 1), 422, "not-refundable");
        assertProblem(shop.refund(UUID.randomUUID(), Shop.newKey(), 1), 404, "unknown-payment");
        assertProblem(
                shop.post("/v1/payments/" + payment + "/refunds", Shop.newKey(), "{\"amount\":1,\"currency\":\"USD\"}"),
                422,
                "not-refundable");
    }

    // --- everything else a client can do wrong ---

    @Test
    void refusesWhatIsNotAPayment() {
        String path = "/v1/payments";
        String good = Shop.body("P2P", shop.alice, shop.bob, 1_000);

        assertProblem(shop.post(path, null, good), 400, "idempotency-key-required");
        assertThat(shop.post(path, Shop.newKey(), good.replace("1000", "0")).statusCode())
                .isEqualTo(400);
        assertThat(shop.post(path, Shop.newKey(), good.replace("1000", "10.5")).statusCode())
                .as("half a paisa")
                .isEqualTo(400);
        assertThat(shop.post(path, Shop.newKey(), good.replace("P2P", "GIFT")).statusCode())
                .isEqualTo(400);
        assertProblem(shop.post(path, Shop.newKey(), good.replace("INR", "XQQ")), 422, "invalid-value");
        assertProblem(
                shop.post(path, Shop.newKey(), Shop.body("P2P", shop.alice, null, 1_000)), 422, "invalid-payment");
        assertProblem(
                shop.post(path, Shop.newKey(), Shop.body("P2P", shop.alice, shop.alice, 1_000)),
                422,
                "invalid-payment");
        assertProblem(
                shop.post(path, Shop.newKey(), Shop.body("REFUND", shop.chai, shop.alice, 1_000)),
                422,
                "invalid-payment");
        assertThat(ledger.balance(shop.alice)).isEqualTo(START);
    }

    @Test
    void aTenantSeesOnlyItsOwnPayments() {
        UUID payment = id(shop.pay("PAYMENT", shop.alice, shop.chai, 1_000));
        Shop other = new Shop(ledger, port);

        assertProblem(other.get(payment), 404, "unknown-payment");
        assertProblem(other.refund(payment, Shop.newKey(), 1), 404, "unknown-payment");
    }

    private static void assertProblem(HttpResponse<String> response, int status, String type) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type")).contains("application/problem+json");
        assertThat(json(response).get("type").asString()).isEqualTo("urn:ledgerline:problem:" + type);
    }

    private static <T> List<T> together(int times, IntFunction<T> work) throws Exception {
        List<T> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<T>> tasks = IntStream.range(0, times)
                    .mapToObj(i -> (Callable<T>) () -> work.apply(i))
                    .toList();
            for (Future<T> result : pool.invokeAll(tasks)) {
                results.add(result.get());
            }
        }
        return results;
    }
}
