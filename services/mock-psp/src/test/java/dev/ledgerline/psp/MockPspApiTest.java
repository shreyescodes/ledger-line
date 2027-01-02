package dev.ledgerline.psp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.sun.net.httpserver.HttpServer;
import dev.ledgerline.common.webhook.WebhookSignature;
import dev.ledgerline.psp.domain.Behaviour;
import dev.ledgerline.testsupport.contract.DashboardContract;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What a client sees over HTTP, and what arrives at its webhook address. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"psp.control-enabled=true", "psp.silence=PT2S", "psp.webhook.first-pause=PT0.05S"})
class MockPspApiTest {

    private static final String SECRET = "mock-psp-test-secret-mock-psp-test-secret";
    private static final AtomicInteger REFUSALS = new AtomicInteger();
    private static final List<Received> RECEIVED = new CopyOnWriteArrayList<>();
    private static final HttpServer RECEIVER = receiver();

    @LocalServerPort
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID account = UUID.randomUUID();

    @DynamicPropertySource
    static void webhookTarget(DynamicPropertyRegistry registry) {
        registry.add(
                "psp.webhook.url",
                () -> "http://localhost:" + RECEIVER.getAddress().getPort() + "/hook");
        registry.add("psp.webhook.secret", () -> SECRET);
    }

    @AfterEach
    void behaveAgain() throws Exception {
        put("/control/behaviour", "{}");
        REFUSALS.set(0);
        http.close();
    }

    @AfterAll
    static void stopReceiver() {
        RECEIVER.stop(0);
    }

    @Test
    void answersWithTheResultAndSendsASignedWebhook() throws Exception {
        UUID id = UUID.randomUUID();

        HttpResponse<String> response = submit(id, 100);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(json(response).get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(get("/psp/payments/" + id).body()).isEqualTo(response.body());

        Received webhook = webhookFor(id);
        assertThat(WebhookSignature.verify(
                        webhook.signature(),
                        webhook.body().getBytes(StandardCharsets.UTF_8),
                        List.of(SECRET),
                        Instant.now(),
                        Duration.ofMinutes(1)))
                .isEqualTo(WebhookSignature.Verdict.VALID);
        JsonNode event = JsonMapper.shared().readTree(webhook.body());
        assertThat(event.get("type").asString()).isEqualTo("payment.updated");
        assertThat(event.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(event.get("amount").asLong()).isEqualTo(100);
    }

    @Test
    void deliversAWebhookAgainUntilItIsAccepted() throws Exception {
        REFUSALS.set(3);
        UUID id = UUID.randomUUID();

        submit(id, 100);

        webhookFor(id);
        assertThat(REFUSALS).as("three refusals, then accepted").hasValue(0);
    }

    @Test
    void saysClearlyThatItDoesNotKnowAPayment() throws Exception {
        HttpResponse<String> response = get("/psp/payments/" + UUID.randomUUID());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(json(response).get("code").asString()).isEqualTo("PAYMENT_NOT_FOUND");
    }

    @Test
    void canStaySilent() throws Exception {
        put("/control/behaviour", "{\"fault\":\"TIMEOUT_AFTER\"}");
        UUID id = UUID.randomUUID();

        assertThatThrownBy(() -> submit(id, 100)).isInstanceOf(HttpTimeoutException.class);

        assertThat(json(get("/psp/payments/" + id)).get("status").asString()).isEqualTo("SUCCEEDED");
    }

    @Test
    void canBreakTheConnectionInTheMiddleOfAResponse() throws Exception {
        put("/control/behaviour", "{\"fault\":\"DROP_AFTER\"}");
        UUID id = UUID.randomUUID();

        // The client's own timeout ends with the response headers, so only a real break ends this soon.
        assertTimeoutPreemptively(
                Duration.ofSeconds(5),
                () -> assertThatThrownBy(() -> submit(id, 100))
                        .isInstanceOf(IOException.class)
                        .isNotInstanceOf(HttpTimeoutException.class));

        assertThat(json(get("/psp/payments/" + id)).get("status").asString()).isEqualTo("SUCCEEDED");
    }

    @Test
    void canFailBeforeAndAfterExecuting() throws Exception {
        put("/control/behaviour", "{\"fault\":\"ERROR_BEFORE\"}");
        UUID before = UUID.randomUUID();
        assertThat(submit(before, 100).statusCode()).isEqualTo(503);
        assertThat(get("/psp/payments/" + before).statusCode()).isEqualTo(404);

        put("/control/behaviour", "{\"fault\":\"ERROR_AFTER\"}");
        UUID after = UUID.randomUUID();
        assertThat(submit(after, 100).statusCode()).isEqualTo(500);
        assertThat(get("/psp/payments/" + after).statusCode()).isEqualTo(200);
    }

    /** The dashboard's chaos panel gets this answer through payment-service (ADR-0046). */
    @Test
    void describesItsBehaviourAsTheDashboardExpects() throws Exception {
        DashboardContract.assertMatches("Behaviour", get("/control/behaviour").body());
        put("/control/behaviour", """
                {"fault":"ERROR_AFTER","faultPercent":50,"faultTimes":2,"statusFault":"TIMEOUT_BEFORE",
                 "webhooks":"LOST","latencyMillis":5}""");
        DashboardContract.assertMatches("Behaviour", get("/control/behaviour").body());

        assertThat(DashboardContract.valuesOf("Fault"))
                .containsExactlyInAnyOrder(
                        Stream.of(Behaviour.Fault.values()).map(Enum::name).toArray(String[]::new));
        assertThat(DashboardContract.valuesOf("WebhookDelivery"))
                .containsExactlyInAnyOrder(
                        Stream.of(Behaviour.Webhooks.values()).map(Enum::name).toArray(String[]::new));
    }

    @Test
    void sendsAChargebackWithItsFee() throws Exception {
        UUID id = UUID.randomUUID();
        submit(id, 99_999);
        webhookFor(id);
        RECEIVED.clear();

        HttpResponse<String> response = send("POST", "/control/chargebacks", "{\"paymentId\":\"%s\"}".formatted(id));

        assertThat(response.statusCode()).isEqualTo(201);
        JsonNode event = JsonMapper.shared().readTree(webhookFor(id).body());
        assertThat(event.get("type").asString()).isEqualTo("chargeback.created");
        assertThat(event.get("chargebackId")).isEqualTo(json(response).get("id"));
        assertThat(event.get("amount").asLong()).isEqualTo(99_999);
        assertThat(event.get("fee").asLong()).isEqualTo(15_000);
    }

    @Test
    void rejectsWhatItCannotRead() throws Exception {
        assertThat(submit(UUID.randomUUID(), 0).statusCode()).isEqualTo(400);
        assertThat(submit(UUID.randomUUID(), "10.5").statusCode())
                .as("half a paisa, which must not become 10")
                .isEqualTo(400);
        assertThat(send("POST", "/psp/payments", "{}").statusCode()).isEqualTo(400);
        assertThat(send("PUT", "/control/behaviour", "{\"faultPercent\":0}").statusCode())
                .isEqualTo(400);
    }

    @Test
    void makesASettlementFileWithAMistakeInIt() throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        submit(first, 100);
        submit(second, 200);
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        String file = "/psp/settlements/" + today + "/" + account;
        assertThat(get(file).statusCode()).as("the day isn't over").isEqualTo(404);
        assertThat(json(get(file)).get("code").asString()).isEqualTo("SETTLEMENT_NOT_READY");

        HttpResponse<String> closed = send("POST", "/control/settlements", """
                {"account":"%s","date":"%s","discrepancies":[
                  {"reason":"AMOUNT_MISMATCH","paymentId":"%s","amount":150}]}""".formatted(account, today, second));

        assertThat(closed.statusCode()).isEqualTo(201);
        JsonNode planted = json(closed).get("planted").get(0);
        assertThat(planted.get("paymentId").asString()).isEqualTo(second.toString());
        assertThat(planted.get("amount").asLong()).as("the right amount").isEqualTo(200);
        HttpResponse<String> csv = get(file);
        assertThat(csv.headers().firstValue("Content-Type"))
                .hasValueSatisfying(type -> assertThat(type).startsWith("text/csv"));
        assertThat(csv.body().lines().map(line -> line.replaceAll("psp_[0-9a-f]{32}", "psp_X")))
                .containsExactly(
                        "settlement_date,psp_ref,ledgerline_ref,type,amount,currency",
                        today + ",psp_X," + first + ",PAY_IN,100,INR",
                        today + ",psp_X," + second + ",PAY_IN,150,INR",
                        "#END 2");
        assertThat(json(get("/psp/settlements/" + today)).get("accounts").get(0).asString())
                .isEqualTo(account.toString());
        assertThat(send(
                                "POST",
                                "/control/settlements",
                                "{\"account\":\"%s\",\"date\":\"%s\"}".formatted(account, today))
                        .statusCode())
                .as("a file never changes")
                .isEqualTo(422);
    }

    private HttpResponse<String> submit(UUID id, long amount) throws Exception {
        return submit(id, Long.toString(amount));
    }

    private HttpResponse<String> submit(UUID id, String amount) throws Exception {
        return send("POST", "/psp/payments", """
                {"account":"%s","paymentId":"%s","kind":"PAY_IN","amount":%s,"currency":"INR","validUntil":"%s"}""".formatted(
                        account, id, amount, Instant.now().plusSeconds(60)));
    }

    private void put(String path, String body) throws Exception {
        assertThat(send("PUT", path, body).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .timeout(Duration.ofSeconds(1))
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    private static Received webhookFor(UUID paymentId) {
        return await().atMost(Duration.ofSeconds(10))
                .until(
                        () -> RECEIVED.stream()
                                .filter(webhook -> webhook.body().contains(paymentId.toString()))
                                .findFirst(),
                        Optional::isPresent)
                .orElseThrow();
    }

    private static HttpServer receiver() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/hook", exchange -> {
                byte[] body = exchange.getRequestBody().readAllBytes();
                boolean refuse = REFUSALS.getAndUpdate(left -> Math.max(0, left - 1)) > 0;
                if (!refuse) {
                    RECEIVED.add(new Received(
                            exchange.getRequestHeaders().getFirst(WebhookSignature.HEADER),
                            new String(body, StandardCharsets.UTF_8)));
                }
                exchange.sendResponseHeaders(refuse ? 503 : 204, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private record Received(String signature, String body) {}
}
