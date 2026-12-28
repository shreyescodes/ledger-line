package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.START;
import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.payment.Shop.json;
import static dev.ledgerline.payment.Shop.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.payment.application.CollectService;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.events.EventSchemas;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Collect requests: one outcome each, and at most one payment (ADR-0034). */
@PaymentIntegrationTest
class CollectRequestIntegrationTest {

    private static final long PRICE = 1_000;

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private MovableClock clock;

    @Autowired
    private CollectService collects;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    private Shop shop;

    @BeforeEach
    void open() {
        psp.behave();
        ledger.clearFault();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        shop = new Shop(ledger, port);
        assertThat(shop.register("alice@acme", shop.alice).statusCode()).isEqualTo(201);
    }

    // --- the usual way ---

    @Test
    void anApprovedRequestIsPaid() {
        UUID request = ask("order-1", 60);
        assertThat(openFor(shop.alice)).containsExactly(request);

        JsonNode payment = json(approve(request, Shop.newKey()));
        shop.awaitStatus(id(payment), "COMPLETED");

        assertThat(payment.get("type").asString()).isEqualTo("PAYMENT");
        assertThat(payment.get("reference").asString()).isEqualTo("order-1");
        assertThat(ledger.balance(shop.alice)).isEqualTo(START - PRICE);
        assertThat(ledger.balance(shop.chai)).as("less the fee of 2%").isEqualTo(START + PRICE - 20);
        JsonNode decided = view(request);
        assertThat(status(decided)).isEqualTo("APPROVED");
        assertThat(decided.get("paymentId").asString()).isEqualTo(id(payment).toString());
        assertThat(openFor(shop.alice)).isEmpty();
        assertThat(events(request)).containsExactly("REQUESTED", "APPROVED");
        assertThat(audited())
                .containsExactly(
                        "POST /v1/collect-requests collect request " + request,
                        "POST /v1/collect-requests/{collectRequestId}/approve payment " + id(payment),
                        "POST /v1/collect-requests/{collectRequestId}/approve collect request " + request);
    }

    @Test
    void aDeclinedRequestCostsNothing() {
        UUID request = ask("order-1", 60);

        assertThat(status(json(decline(request)))).isEqualTo("DECLINED");
        assertThat(decline(request).statusCode()).as("again").isEqualTo(200);

        HttpResponse<String> tooLate = approve(request, Shop.newKey());
        assertThat(tooLate.statusCode()).isEqualTo(409);
        assertThat(json(tooLate).get("type").asString()).isEqualTo("urn:ledgerline:problem:collect-request-closed");
        assertThat(payments("order-1")).isZero();
        assertThat(events(request)).containsExactly("REQUESTED", "DECLINED");
        assertThat(audited()).as("asked and declined, once each").hasSize(2);
    }

    @Test
    void theClockDecidesWhenARequestHasExpiredNotTheJob() {
        UUID request = ask("order-1", 60);
        clock.advance(Duration.ofSeconds(60));

        // The job may or may not have run by now.
        assertThat(status(view(request))).isEqualTo("EXPIRED");
        assertThat(approve(request, Shop.newKey()).statusCode()).isEqualTo(409);
        assertThat(decline(request).statusCode()).isEqualTo(409);
        assertThat(openFor(shop.alice)).isEmpty();
        assertThat(payments("order-1")).isZero();

        await().untilAsserted(() -> assertThat(events(request)).containsExactly("REQUESTED", "EXPIRED"));
        assertThat(view(request).get("updatedAt")).isEqualTo(view(request).get("expiresAt"));
    }

    @Test
    void anApprovalStandsEvenIfThePaymentFails() {
        UUID request = id(json(askFor(START + 1, "order-1", Shop.newKey())));

        UUID payment = id(json(approve(request, Shop.newKey())));

        assertThat(shop.awaitStatus(payment, "FAILED").get("failureCode").asString())
                .isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(status(view(request))).isEqualTo("APPROVED");
        assertThat(approve(request, Shop.newKey()).statusCode())
                .as("one yes is good for one attempt")
                .isEqualTo(409);
    }

    // --- retries ---

    @Test
    void askingAgainWithTheSameKeyAsksOnce() {
        String key = Shop.newKey();
        HttpResponse<String> first = askFor(PRICE, "order-1", key);
        ledger.failAfter(0, FakeLedger.Fault.UNAVAILABLE);

        HttpResponse<String> second = askFor(PRICE, "order-1", key);

        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(second.body()).as("even while the ledger is down").isEqualTo(first.body());
        assertThat(second.headers().firstValue("Idempotency-Replayed")).hasValue("true");
        assertThat(ledger.faults()).as("nobody asked the ledger").isZero();
        assertThat(openFor(shop.alice)).hasSize(1);
        assertThat(askFor(PRICE + 1, "order-1", key).statusCode()).isEqualTo(422);
    }

    @Test
    void approvingFiftyTimesWithOneKeyPaysOnce() throws Exception {
        UUID request = ask("order-1", 60);
        String key = Shop.newKey();

        List<HttpResponse<String>> answers = together(Collections.nCopies(50, () -> approve(request, key)));

        assertThat(answers)
                .extracting(HttpResponse::body)
                .containsOnly(answers.getFirst().body());
        assertThat(answers).extracting(HttpResponse::statusCode).containsAnyOf(201, 202);
        assertThat(payments("order-1")).isEqualTo(1);
    }

    /** The answer to the first approval got lost, and the client starts all over with a new key. */
    @Test
    void approvingAgainWithANewKeyPaysNothingMore() {
        UUID request = ask("order-1", 60);
        shop.awaitStatus(id(json(approve(request, Shop.newKey()))), "COMPLETED");

        assertThat(approve(request, Shop.newKey()).statusCode()).isEqualTo(409);
        assertThat(payments("order-1")).isEqualTo(1);
    }

    // --- Stage 5b acceptance ---

    /**
     * Approvals, declines and the expiry job all hit the same request at once, in most rounds with the
     * deadline somewhere in between. There is one outcome, everybody was told the truth about it, and there is
     * a payment if and only if it is APPROVED.
     */
    @Test
    void howeverManyDecideAtOnceThereIsOneOutcomeAndAtMostOnePayment() throws Exception {
        Random random = new Random(20_261_228);
        Map<String, Integer> outcomes = new TreeMap<>();
        for (int round = 0; round < 40; round++) {
            String reference = "round-" + round;
            UUID request = ask(reference, 60);
            List<Callable<String>> everybody = new ArrayList<>();
            // Declining is less work than approving, so without a random start it would always win.
            Duration approveAfter = moment(random);
            Duration declineAfter = moment(random);
            for (int i = 0; i < 8; i++) {
                everybody.add(() -> {
                    Thread.sleep(approveAfter);
                    return "approve " + approve(request, Shop.newKey()).statusCode();
                });
                everybody.add(() -> {
                    Thread.sleep(declineAfter);
                    return "decline " + decline(request).statusCode();
                });
            }
            if (round % 3 != 0) {
                Duration endAfter = moment(random);
                everybody.add(() -> {
                    Thread.sleep(endAfter);
                    clock.advance(Duration.ofSeconds(60));
                    return "time is up";
                });
            }
            for (int i = 0; i < 3; i++) {
                everybody.add(() -> "expired up to " + collects.expireOverdue(100));
            }
            Collections.shuffle(everybody, random);

            List<String> answers = together(everybody);

            long approved =
                    answers.stream().filter(a -> a.matches("approve 20[12]")).count();
            long declined = answers.stream().filter("decline 200"::equals).count();
            await().untilAsserted(() -> assertThat(events(request)).hasSize(2));
            String outcome = status(view(request));
            outcomes.merge(outcome, 1, Integer::sum);
            assertThat(answers.stream().filter(a -> a.startsWith("approve ") || a.startsWith("decline ")))
                    .as(reference)
                    .allMatch(a -> a.matches(".* (200|201|202|409)"));
            assertThat(approved)
                    .as("%s: approvals, %s", reference, outcome)
                    .isEqualTo(outcome.equals("APPROVED") ? 1 : 0);
            assertThat(declined > 0).as("%s: declined, %s", reference, outcome).isEqualTo(outcome.equals("DECLINED"));
            assertThat(payments(reference)).as("%s: payments", reference).isEqualTo(approved);
            assertThat(events(request)).as("%s: events", reference).containsExactly("REQUESTED", outcome);
        }
        System.out.println("COLLECT 40 rounds of 8 approvals, 8 declines and an expiry at once: " + outcomes);
        assertThat(outcomes)
                .as("a race that the same side always wins proves nothing")
                .containsOnlyKeys("APPROVED", "DECLINED", "EXPIRED");
    }

    // --- what is refused ---

    @Test
    void onlyMerchantsCanAskAndOnlyCustomersCanBeAsked() {
        var _ = shop.register("chai@acme", shop.chai);

        assertThat(problem(askAs(shop.bob, "alice@acme"))).isEqualTo("422 account-not-allowed");
        assertThat(problem(askAs(shop.chai, "chai@acme"))).isEqualTo("422 account-not-allowed");
        assertThat(problem(askAs(UUID.randomUUID(), "alice@acme"))).isEqualTo("422 account-not-allowed");
        assertThat(problem(askAs(shop.chai, "nobody@acme"))).isEqualTo("404 unknown-address");
        assertThat(openFor(shop.alice)).isEmpty();
    }

    @Test
    void aRequestNeedsAKeyAndASensibleDeadline() {
        assertThat(shop.post("/v1/collect-requests", null, body(shop.chai, "alice@acme", PRICE, "x", 60))
                        .statusCode())
                .isEqualTo(400);
        assertThat(shop.post("/v1/collect-requests", Shop.newKey(), body(shop.chai, "alice@acme", PRICE, "x", 59))
                        .statusCode())
                .isEqualTo(400);
        assertThat(shop.post(
                                "/v1/collect-requests",
                                Shop.newKey(),
                                body(shop.chai, "alice@acme", PRICE, "x", 2_592_001))
                        .statusCode())
                .isEqualTo(400);
        assertThat(shop.post("/v1/collect-requests/" + UUID.randomUUID() + "/approve", null, "")
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    void anotherTenantCanNeitherSeeNorDecideIt() {
        UUID request = ask("order-1", 60);
        Shop other = new Shop(ledger, port);
        String path = "/v1/collect-requests/" + request;

        assertThat(other.get(path).statusCode()).isEqualTo(404);
        assertThat(other.post(path + "/approve", Shop.newKey(), "").statusCode())
                .isEqualTo(404);
        assertThat(other.post(path + "/decline", null, "").statusCode()).isEqualTo(404);
        assertThat(json(other.get("/v1/collect-requests?payerAccountId=" + shop.alice))
                        .get("items"))
                .isEmpty();
        assertThat(status(view(request))).isEqualTo("REQUESTED");
    }

    @Test
    void whatIsOpenComesInPages() {
        List<UUID> all = List.of(ask("order-1", 60), ask("order-2", 60), ask("order-3", 60));
        String path = "/v1/collect-requests?limit=2&payerAccountId=" + shop.alice;

        assertThat(ids(shop.get(path))).isEqualTo(all.subList(0, 2));
        assertThat(ids(shop.get(path + "&after=" + all.get(1)))).isEqualTo(all.subList(2, 3));
    }

    /** The database keeps the rules even if the code has a bug. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE collect_request SET state = 'APPROVED' WHERE id = ?",
                "UPDATE collect_request SET payment_id = (SELECT id FROM payment LIMIT 1) WHERE id = ?",
                "UPDATE collect_request SET state = 'DECLINED', state_since = expires_at WHERE id = ?",
                "UPDATE collect_request SET state = 'EXPIRED' WHERE id = ?",
                "UPDATE collect_request SET amount = amount + 1 WHERE id = ?",
                "UPDATE collect_request SET expires_at = expires_at + interval '1 day' WHERE id = ?",
                "DELETE FROM collect_request WHERE id = ?"
            })
    void refusesToBreakTheRules(String sql) {
        UUID request = ask("order-1", 60);

        assertThatThrownBy(() -> jdbc.update(sql, request)).isInstanceOf(DataAccessException.class);

        assertThat(status(view(request))).isEqualTo("REQUESTED");
    }

    @Test
    void whatIsDecidedStaysDecided() {
        UUID request = ask("order-1", 60);
        var _ = decline(request);

        assertThatThrownBy(() -> jdbc.update(
                        "UPDATE collect_request SET state = 'REQUESTED', state_since = created_at WHERE id = ?",
                        request))
                .hasStackTraceContaining("is DECLINED for good");
    }

    // --- helpers ---

    private static Duration moment(Random random) {
        return Duration.ofNanos(random.nextLong(Duration.ofMillis(15).toNanos()));
    }

    private UUID ask(String reference, int seconds) {
        HttpResponse<String> response = shop.post(
                "/v1/collect-requests", Shop.newKey(), body(shop.chai, "alice@acme", PRICE, reference, seconds));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return id(json(response));
    }

    private HttpResponse<String> askFor(long amount, String reference, String key) {
        return shop.post("/v1/collect-requests", key, body(shop.chai, "alice@acme", amount, reference, 60));
    }

    private HttpResponse<String> askAs(UUID payee, String payer) {
        return shop.post("/v1/collect-requests", Shop.newKey(), body(payee, payer, PRICE, "order-1", 60));
    }

    private static String body(UUID payee, String payer, long amount, String reference, int seconds) {
        return """
                {"payeeAccountId":"%s","payerAddress":"%s","amount":%d,"currency":"INR","reference":"%s",
                 "validForSeconds":%d}""".formatted(payee, payer, amount, reference, seconds);
    }

    private HttpResponse<String> approve(UUID request, String key) {
        return shop.post("/v1/collect-requests/" + request + "/approve", key, "");
    }

    private HttpResponse<String> decline(UUID request) {
        return shop.post("/v1/collect-requests/" + request + "/decline", null, "");
    }

    private JsonNode view(UUID request) {
        return json(shop.get("/v1/collect-requests/" + request));
    }

    private List<UUID> openFor(UUID payer) {
        return ids(shop.get("/v1/collect-requests?payerAccountId=" + payer));
    }

    private static List<UUID> ids(HttpResponse<String> page) {
        List<UUID> ids = new ArrayList<>();
        json(page).get("items").forEach(item -> ids.add(id(item)));
        return ids;
    }

    private static String problem(HttpResponse<String> response) {
        return response.statusCode() + " "
                + json(response).get("type").asString().replace("urn:ledgerline:problem:", "");
    }

    private long payments(String reference) {
        Long found = jdbc.queryForObject(
                "SELECT count(*) FROM payment WHERE tenant_id = ? AND reference = ?",
                Long.class,
                shop.tenant.value(),
                reference);
        return found == null ? 0 : found;
    }

    /** The statuses that were published for a request, in order. Each event has to match its schema. */
    private List<String> events(UUID request) {
        return jdbc
                .queryForList(
                        "SELECT payload FROM outbox WHERE tenant_id = ? AND event_key = ? ORDER BY seq",
                        String.class,
                        shop.tenant.value(),
                        request.toString())
                .stream()
                .peek(EventSchemas::assertPublishable)
                .map(event -> JsonMapper.shared()
                        .readTree(event)
                        .get("data")
                        .get("status")
                        .asString())
                .toList();
    }

    private List<String> audited() {
        return jdbc.queryForList(
                "SELECT action || ' ' || target FROM audit_log WHERE tenant_id = ? AND target NOT LIKE 'payment address%'"
                        + " ORDER BY id",
                String.class, shop.tenant.value());
    }

    private static <T> List<T> together(List<? extends Callable<T>> work) throws Exception {
        List<T> results = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<T> result : threads.invokeAll(work)) {
                results.add(result.get());
            }
        }
        return results;
    }
}
