package dev.ledgerline.notification;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.testsupport.token.TokenIssuer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A merchant's application, with an account at a tenant of its own. */
final class Merchant {

    static final String[] SCOPES = {"webhooks:read", "webhooks:write"};
    static final String ENDPOINTS = "/v1/webhook-endpoints";

    final UUID tenant;
    final UUID account = UUID.randomUUID();

    private final HttpClient http = HttpClient.newHttpClient();
    private final String base;

    Merchant(int port) {
        this(port, UUID.randomUUID());
    }

    Merchant(int port, UUID tenant) {
        this.base = "http://localhost:" + port;
        this.tenant = tenant;
    }

    HttpResponse<String> register(UUID accountId, String url) {
        return post(ENDPOINTS, """
                {"accountId":"%s","url":"%s"}""".formatted(accountId, url));
    }

    /** Registers an endpoint for its own account and expects that to work. */
    JsonNode register(String url) {
        HttpResponse<String> response = register(account, url);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return json(response);
    }

    HttpResponse<String> get(String path) {
        return send("GET", path, BodyPublishers.noBody());
    }

    HttpResponse<String> post(String path, String body) {
        return send("POST", path, BodyPublishers.ofString(body));
    }

    HttpResponse<String> delete(String path) {
        return send("DELETE", path, BodyPublishers.noBody());
    }

    static JsonNode json(HttpResponse<String> response) {
        return JsonMapper.shared().readTree(response.body());
    }

    static String path(JsonNode endpoint) {
        return ENDPOINTS + "/" + endpoint.get("id").asString();
    }

    private HttpResponse<String> send(String method, String path, BodyPublisher body) {
        String token = TokenIssuer.shared()
                .token("notification-service")
                .tenant(tenant)
                .scopes(SCOPES)
                .bearer();
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .method(method, body)
                .header("Authorization", token)
                .header("Content-Type", "application/json")
                .build();
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
