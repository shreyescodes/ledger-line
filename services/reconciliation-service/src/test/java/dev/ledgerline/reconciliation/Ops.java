package dev.ledgerline.reconciliation;

import dev.ledgerline.reconciliation.domain.TenantId;
import dev.ledgerline.security.Caller;
import dev.ledgerline.testsupport.token.TokenIssuer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** An operator, one of our own people, who works on one tenant's breaks through the HTTP API. */
final class Ops {

    static final String[] SCOPES = {"reconciliation:read", "reconciliation:run", "reconciliation:resolve"};

    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private final String base;
    private final TenantId tenant;
    private final String operator;

    /**
     * An answer.
     *
     * @param body null if there was none
     */
    record Answer(int status, JsonNode body) {

        /** The last part of a problem's type, e.g. "break-not-open". */
        String problem() {
            return body.get("type").asString().replace("urn:ledgerline:problem:", "");
        }
    }

    Ops(int port, TenantId tenant, String operator) {
        this.base = "http://localhost:" + port;
        this.tenant = tenant;
        this.operator = operator;
    }

    Answer get(String path) {
        return send("GET", path, null);
    }

    Answer put(String path) {
        return send("PUT", path, null);
    }

    Answer note(UUID breakId, String body) {
        return send("POST", "/v1/breaks/" + breakId + "/notes", body);
    }

    /** Single quotes in the body are read as double ones. */
    Answer resolve(UUID breakId, String body) {
        return send("PUT", "/v1/breaks/" + breakId + "/resolution", body.replace('\'', '"'));
    }

    static String moveTo(UUID account, String note) {
        return "{'action':'MOVE','destinations':[{'currency':'INR','accountId':'%s'}],'note':'%s'}"
                .formatted(account, note);
    }

    /** Operators work for every tenant, so their token names none. */
    private String token() {
        return TokenIssuer.shared()
                .token("reconciliation-service")
                .name(operator)
                .scopes("reconciliation:read", "reconciliation:run", "reconciliation:resolve", Caller.ANY_TENANT)
                .bearer();
    }

    private Answer send(String method, String path, String body) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", token())
                .header(Caller.TENANT_HEADER, tenant.toString())
                .header("Content-Type", "application/json")
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
        try {
            HttpResponse<String> response = HTTP.send(request.build(), BodyHandlers.ofString());
            return new Answer(
                    response.statusCode(),
                    response.body().isEmpty() ? null : JsonMapper.shared().readTree(response.body()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
