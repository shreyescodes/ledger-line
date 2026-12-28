package dev.ledgerline.e2e;

import dev.ledgerline.testsupport.token.TokenIssuer;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A well-behaved client of one service: one idempotency key per request, and the same key again
 * until there is an answer. Connection errors, 5xx and 409 (contention) all mean "no answer yet".
 */
final class ApiClient {

    private static final Duration GIVE_UP_AFTER = Duration.ofMinutes(2);

    final AtomicInteger retries = new AtomicInteger();

    private final ServiceProcess service;
    private final HttpClient http;
    private final UUID tenant;
    private final String operator;

    /**
     * For a tenant's own application.
     *
     * @param tenant null for the PSP simulator, which knows no tenants and asks for no token
     */
    ApiClient(ServiceProcess service, HttpClient http, UUID tenant) {
        this(service, http, tenant, null);
    }

    /** For one of our own people, who say in a header for which tenant they work. */
    ApiClient(ServiceProcess service, HttpClient http, UUID tenant, String operator) {
        this.service = service;
        this.http = http;
        this.tenant = tenant;
        this.operator = operator;
    }

    JsonNode get(String path) throws InterruptedException {
        return send(request(path).GET());
    }

    JsonNode put(String path, String body) throws InterruptedException {
        return send(request(path).PUT(HttpRequest.BodyPublishers.ofString(body)));
    }

    JsonNode post(String path, String body) throws InterruptedException {
        return send(request(path)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(body)));
    }

    private HttpRequest.Builder request(String path) {
        HttpRequest.Builder request = HttpRequest.newBuilder(service.url(path))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json");
        if (tenant != null) {
            request.header("Authorization", token());
        }
        if (operator != null) {
            request.header("X-Tenant-Id", tenant.toString());
        }
        return request;
    }

    private String token() {
        TokenIssuer.Token token = TokenIssuer.shared().token(service.name());
        String[] scopes = {
            "ledger:read",
            "ledger:write",
            "payments:read",
            "payments:write",
            "reconciliation:read",
            "reconciliation:run",
            "reconciliation:resolve",
            "webhooks:read",
            "webhooks:write"
        };
        if (operator == null) {
            return token.tenant(tenant).scopes(scopes).bearer();
        }
        return token.name(operator)
                .scopes(String.join(" ", scopes), "tenants:act")
                .bearer();
    }

    private JsonNode send(HttpRequest.Builder builder) throws InterruptedException {
        HttpRequest request = builder.build();
        long deadline = System.nanoTime() + GIVE_UP_AFTER.toNanos();
        String last = "no answer";
        while (System.nanoTime() < deadline) {
            try {
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() / 100 == 2) {
                    return JsonMapper.shared().readTree(response.body());
                }
                last = response.statusCode() + " " + response.body();
                if (response.statusCode() < 500 && response.statusCode() != 409) {
                    throw new IllegalStateException(request.uri() + " was refused: " + last);
                }
            } catch (IOException e) {
                last = e.toString();
            }
            retries.incrementAndGet();
            Thread.sleep(50);
        }
        throw new IllegalStateException(request.uri() + " never succeeded: " + last);
    }
}
