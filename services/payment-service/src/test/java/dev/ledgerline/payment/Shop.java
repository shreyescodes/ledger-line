package dev.ledgerline.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.testsupport.token.TokenIssuer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** One tenant with a few accounts, and an HTTP client for the public API. Each test opens its own. */
final class Shop {

    static final long START = 100_000;
    static final String[] SCOPES = {"payments:read", "payments:write", "payments:settle"};

    final TenantId tenant = new TenantId(UUID.randomUUID());
    final UUID alice;
    final UUID bob;
    final UUID chai;

    private final HttpClient http = HttpClient.newHttpClient();
    private final String base;

    Shop(FakeLedger ledger, int port) {
        this.base = "http://localhost:" + port;
        this.alice = ledger.open(tenant, AccountKind.CUSTOMER_WALLET, "INR", START);
        this.bob = ledger.open(tenant, AccountKind.CUSTOMER_WALLET, "INR", START);
        this.chai = ledger.open(tenant, AccountKind.MERCHANT, "INR", START);
    }

    static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    static UUID id(JsonNode payment) {
        return UUID.fromString(payment.get("id").asString());
    }

    static String status(JsonNode payment) {
        return payment.get("status").asString();
    }

    static String body(String type, UUID payer, UUID payee, long amount) {
        return """
                {"type":"%s","payerAccountId":%s,"payeeAccountId":%s,"amount":%d,"currency":"INR"}""".formatted(type, quoted(payer), quoted(payee), amount);
    }

    /** Creates a payment and expects it to be accepted. */
    JsonNode pay(String type, UUID payer, UUID payee, long amount) {
        HttpResponse<String> response = post("/v1/payments", newKey(), body(type, payer, payee, amount));
        assertThat(response.statusCode()).as(response.body()).isIn(201, 202);
        return json(response);
    }

    HttpResponse<String> refund(UUID payment, String key, long amount) {
        return post(
                "/v1/payments/" + payment + "/refunds", key, "{\"amount\":%d,\"currency\":\"INR\"}".formatted(amount));
    }

    HttpResponse<String> get(UUID payment) {
        return get("/v1/payments/" + payment);
    }

    /** Tells the service what the settlement files say about a payment. */
    HttpResponse<String> finding(UUID payment, String body) {
        return send(request("/v1/payments/" + payment + "/settlement")
                .PUT(HttpRequest.BodyPublishers.ofString(body))
                .build());
    }

    HttpResponse<String> get(String path) {
        return send(request(path).build());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", token())
                .header("Content-Type", "application/json");
    }

    private String token() {
        return TokenIssuer.shared()
                .token("payment-service")
                .tenant(tenant.value())
                .scopes(SCOPES)
                .bearer();
    }

    HttpResponse<String> post(String path, String key, String body) {
        HttpRequest.Builder request = request(path).POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return send(request.build());
    }

    /** Lets an address lead to this account. */
    HttpResponse<String> register(String address, UUID account) {
        return post("/v1/payment-addresses", null, """
                {"address":"%s","accountId":"%s"}""".formatted(address, account));
    }

    int delete(String path) {
        return send(request(path).DELETE().build()).statusCode();
    }

    int webhook(String signature, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/psp/webhooks"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (signature != null) {
            request.header("Webhook-Signature", signature);
        }
        return send(request.build()).statusCode();
    }

    JsonNode awaitStatus(UUID payment, String expected) {
        return await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> json(get(payment)), now -> status(now).equals(expected));
    }

    /** The states a payment went through, in order. */
    List<String> path(UUID payment) {
        List<String> states = new ArrayList<>();
        json(get(payment))
                .get("history")
                .forEach(step -> states.add(step.get("to").asString()));
        return states;
    }

    static String newKey() {
        return UUID.randomUUID().toString();
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String quoted(UUID id) {
        return id == null ? null : "\"" + id + "\"";
    }
}
