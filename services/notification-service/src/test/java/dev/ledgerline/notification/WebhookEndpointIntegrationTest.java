package dev.ledgerline.notification;

import static dev.ledgerline.notification.Merchant.ENDPOINTS;
import static dev.ledgerline.notification.Merchant.json;
import static dev.ledgerline.notification.Merchant.path;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.testsupport.audit.AuditLogTable;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/** Merchants say where they want to hear about their payments (ADR-0035). */
@NotificationIntegrationTest
class WebhookEndpointIntegrationTest {

    private static final String URL = "https://shop.example/hooks";

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @LocalServerPort
    private int port;

    private Merchant merchant;

    @BeforeEach
    void open() {
        merchant = new Merchant(port);
    }

    @Test
    void theSecretIsShownOnceAndStoredNowhere() {
        JsonNode created = merchant.register(URL);
        String secret = created.get("secret").asString();

        assertThat(secret).startsWith("whsec_");
        assertThat(created.get("status").asString()).isEqualTo("ACTIVE");
        JsonNode seen = json(merchant.get(path(created)));
        assertThat(seen.has("secret")).isFalse();
        assertThat(seen.get("url").asString()).isEqualTo(URL);
        assertThat(owner.queryForObject(
                        "SELECT webhook_endpoint::text FROM webhook_endpoint WHERE id = ?::uuid",
                        String.class,
                        created.get("id").asString()))
                .doesNotContain(secret, secret.substring("whsec_".length()));
    }

    @Test
    void aRepeatedRegistrationMakesNoSecondEndpoint() {
        var _ = merchant.register(URL);

        assertThat(problem(merchant.register(merchant.account, URL))).isEqualTo("409 webhook-endpoint-exists");
        assertThat(urls()).containsExactly(URL);
    }

    @Test
    void aRemovedEndpointIsGoneAndItsUrlIsFreeAgain() {
        JsonNode first = merchant.register(URL);
        assertThat(merchant.delete(path(first)).statusCode()).isEqualTo(204);

        assertThat(problem(merchant.get(path(first)))).isEqualTo("404 unknown-webhook-endpoint");
        assertThat(problem(merchant.delete(path(first)))).isEqualTo("404 unknown-webhook-endpoint");
        assertThat(urls()).isEmpty();

        JsonNode second = merchant.register(URL);
        assertThat(second.get("secret").asString())
                .as("a new endpoint has a new secret")
                .isNotEqualTo(first.get("secret").asString());
    }

    @Test
    void aNewSecretReplacesTheOldOne() {
        JsonNode created = merchant.register(URL);

        JsonNode replaced = json(merchant.post(path(created) + "/secret", ""));

        assertThat(replaced.get("id")).isEqualTo(created.get("id"));
        assertThat(replaced.get("secret").asString())
                .startsWith("whsec_")
                .isNotEqualTo(created.get("secret").asString());
    }

    @Test
    void anAccountHasAtMostFiveEvenIfTheyAreRegisteredAtOnce() throws Exception {
        List<Future<HttpResponse<String>>> answers = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                String url = URL + "/" + i;
                answers.add(pool.submit(() -> merchant.register(merchant.account, url)));
            }
        }

        List<String> refusals = new ArrayList<>();
        for (Future<HttpResponse<String>> answer : answers) {
            if (answer.get().statusCode() != 201) {
                refusals.add(problem(answer.get()));
            }
        }
        assertThat(refusals).hasSize(15).containsOnly("409 too-many-webhook-endpoints");
        assertThat(urls()).hasSize(5);
    }

    @Test
    void whatIsNotAUrlIsRefused() {
        assertThat(problem(merchant.register(merchant.account, "not a url"))).isEqualTo("422 invalid-value");
        assertThat(problem(merchant.register(merchant.account, "ftp://shop.example/")))
                .isEqualTo("422 webhook-url-not-allowed");
        assertThat(merchant.register(merchant.account, "https://shop.example/" + "x".repeat(2048))
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    void anotherTenantFindsNothing() {
        JsonNode created = merchant.register(URL);
        Merchant other = new Merchant(port);

        assertThat(problem(other.get(path(created)))).isEqualTo("404 unknown-webhook-endpoint");
        assertThat(problem(other.delete(path(created)))).isEqualTo("404 unknown-webhook-endpoint");
        assertThat(problem(other.post(path(created) + "/secret", ""))).isEqualTo("404 unknown-webhook-endpoint");
        assertThat(json(other.get(ENDPOINTS + "?accountId=" + merchant.account)).get("items"))
                .isEmpty();
    }

    @Test
    void everyChangeSaysWhoMadeIt() {
        JsonNode created = merchant.register(URL);
        var _ = merchant.register(merchant.account, URL); // a refusal
        var _ = merchant.post(path(created) + "/enable", ""); // changes nothing
        var _ = merchant.post(path(created) + "/secret", "");
        var _ = merchant.delete(path(created));

        AuditLogTable log = new AuditLogTable(owner);
        String target = " webhook endpoint " + created.get("id").asString();
        assertThat(log.of(merchant.tenant))
                .extracting(entry -> entry.action() + " " + entry.target())
                .containsExactly(
                        "POST /v1/webhook-endpoints" + target,
                        "POST /v1/webhook-endpoints/{endpointId}/secret" + target,
                        "DELETE /v1/webhook-endpoints/{endpointId}" + target);
        log.assertCanOnlyGrow();
    }

    private List<String> urls() {
        List<String> urls = new ArrayList<>();
        json(merchant.get(ENDPOINTS + "?accountId=" + merchant.account))
                .get("items")
                .forEach(endpoint -> urls.add(endpoint.get("url").asString()));
        return urls;
    }

    private static String problem(HttpResponse<String> response) {
        String type = json(response).get("type").asString();
        return response.statusCode() + " " + type.substring(type.lastIndexOf(':') + 1);
    }
}
