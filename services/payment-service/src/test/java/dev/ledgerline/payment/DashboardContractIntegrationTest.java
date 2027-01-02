package dev.ledgerline.payment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.payment.HttpStub.Reply;
import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.payment.domain.PaymentType;
import dev.ledgerline.testsupport.contract.DashboardContract;
import dev.ledgerline.testsupport.token.TokenIssuer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sends what the dashboard sends, and checks that the answers are what its contract promises (ADR-0046). */
@PaymentIntegrationTest
@TestPropertySource(properties = "payment.ops.demo-enabled=true")
@Import(DashboardContractIntegrationTest.Monitoring.class)
class DashboardContractIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Monitoring {

        @Bean
        HttpStub prometheus() {
            return new HttpStub(_ -> Reply.of(200, """
                    {"status":"success","data":{"resultType":"vector","result":[
                      {"metric":{"__name__":"payments_open","state":"PENDING_PSP","instance":"payment-service:8080"},
                       "value":[1767200000.123,"3"]}]}}"""));
        }

        @Bean
        DynamicPropertyRegistrar prometheusUrl(HttpStub prometheus) {
            return registry -> registry.add("payment.ops.prometheus-url", prometheus::url);
        }
    }

    @Autowired
    private FakeLedger ledger;

    @LocalServerPort
    private int port;

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    private final DashboardContract contract = DashboardContract.of("payment");
    private Shop shop;

    @BeforeEach
    void open() {
        shop = new Shop(ledger, port);
    }

    @Test
    void everythingTheDashboardAsksForIsAnsweredAsPromised() throws Exception {
        JsonNode created = call("POST", "/v1/payments", Shop.body("P2P", shop.alice, shop.bob, 100));
        call("POST", "/v1/payments", """
                {"type":"TOP_UP","payeeAccountId":"%s","amount":100,"currency":"INR","reference":"contract-1"}""".formatted(shop.alice));
        JsonNode failed = call("POST", "/v1/payments", Shop.body("PAYMENT", shop.alice, shop.chai, Shop.START + 1));

        JsonNode page = call("GET", "/v1/payments/recent?limit=2", null);
        assertThat(page.get("items")).hasSize(2);
        JsonNode older = call(
                "GET", "/v1/payments/recent?before=" + page.get("nextCursor").asString(), null);
        assertThat(older.get("items")).as("the cursor").containsExactly(created);
        assertThat(call("GET", "/v1/payments/recent?status=FAILED", null).get("items"))
                .as("the filter")
                .containsExactly(failed);

        call("GET", "/v1/payments/" + Shop.id(created), null);
        call("GET", "/v1/payments/" + Shop.id(failed), null);
        contract.check("GET", "/v1/payments/feed", null, 200, firstEvent());

        call("GET", "/v1/ops/features", null);
        assertThat(call("GET", "/v1/ops/metrics", null)).hasSize(1);
        call("GET", "/v1/ops/chaos", null);
        call("PUT", "/v1/ops/chaos", """
                {"fault":"ERROR_AFTER","statusFault":"NONE","webhooks":"LOST","latencyMillis":5,"faultPercent":50,\
                "faultTimes":null}""");
        call("PUT", "/v1/ops/chaos", "{}");
        contract.assertEverythingChecked();
    }

    /** A new one would reach the dashboard as a value it has never heard of. */
    @Test
    void theContractNamesEveryStateAndType() {
        assertThat(DashboardContract.valuesOf("PaymentState")).containsExactlyInAnyOrder(names(PaymentState.values()));
        assertThat(DashboardContract.valuesOf("PaymentType")).containsExactlyInAnyOrder(names(PaymentType.values()));
    }

    private static String[] names(Enum<?>... values) {
        return Stream.of(values).map(Enum::name).toArray(String[]::new);
    }

    private JsonNode call(String method, String path, String body) throws Exception {
        HttpResponse<String> answer = http.send(
                request(path)
                        .header("Idempotency-Key", Shop.newKey())
                        .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body))
                        .build(),
                BodyHandlers.ofString());
        contract.check(method, path, body, answer.statusCode(), answer.body());
        return JsonMapper.shared().readTree(answer.body());
    }

    private String firstEvent() throws IOException, InterruptedException {
        var answer = http.send(request("/v1/payments/feed").build(), BodyHandlers.ofInputStream());
        try (var lines = new BufferedReader(new InputStreamReader(answer.body(), StandardCharsets.UTF_8))) {
            return lines.lines()
                    .filter(line -> line.startsWith("data: "))
                    .findFirst()
                    .orElseThrow()
                    .substring("data: ".length());
        }
    }

    /** The token that Keycloak gives an operator at the dashboard. */
    private HttpRequest.Builder request(String path) {
        UUID tenant = shop.tenant.value();
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(25))
                .header("Content-Type", "application/json")
                .header("X-Tenant-Id", tenant.toString())
                .header(
                        "Authorization",
                        TokenIssuer.shared()
                                .token("payment-service")
                                .scopes("payments:read", "payments:write", "ops:monitor", "ops:chaos", "tenants:act")
                                .claim("azp", "ops-dashboard")
                                .claim("ledgerline_roles", List.of("dashboard-operator"))
                                .bearer());
    }
}
