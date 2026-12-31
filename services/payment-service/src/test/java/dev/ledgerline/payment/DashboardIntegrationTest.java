package dev.ledgerline.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.testsupport.token.TokenIssuer;
import io.micrometer.core.instrument.LongTaskTimer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

@PaymentIntegrationTest
class DashboardIntegrationTest {

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private MeterRegistry meters;

    @LocalServerPort
    private int port;

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void feedStartsWithARecentSnapshotAndStreamsNewPaymentsForThisTenant() throws Exception {
        Shop shop = new Shop(ledger, port);
        Shop other = new Shop(ledger, port);
        String first = shop.pay("P2P", shop.alice, shop.bob, 100).get("id").asString();
        String privateId =
                other.pay("P2P", other.alice, other.bob, 100).get("id").asString();
        String token = TokenIssuer.shared()
                .token("payment-service")
                .scopes("payments:read", "tenants:act")
                .bearer();
        var response = http.send(
                call("/v1/payments/feed", shop.tenant.value(), token)
                        .header("Accept", "text/event-stream")
                        .build(),
                HttpResponse.BodyHandlers.ofInputStream());
        try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Content-Type"))
                    .hasValueSatisfying(contentType -> assertThat(contentType).startsWith("text/event-stream"));
            assertThat(snapshot(reader)).contains(first).doesNotContain(privateId);
            String second = shop.pay("P2P", shop.alice, shop.bob, 200).get("id").asString();
            assertThat(snapshot(reader)).contains(second, first).doesNotContain(privateId);
        }
    }

    /**
     * It lasts as long as somebody watches. Counted as a request it would be a slow one, and an open
     * dashboard alone would set off the alerts of the SLO payment-api-fast.
     */
    @Test
    void theFeedIsNotCountedAsASlowRequest() throws Exception {
        String token = TokenIssuer.shared()
                .token("payment-service")
                .scopes("payments:read", "tenants:act")
                .bearer();
        var response = http.send(
                call("/v1/payments/feed", UUID.randomUUID(), token).build(), HttpResponse.BodyHandlers.ofInputStream());
        try (var reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            assertThat(snapshot(reader)).as("the stream is open").contains("\"items\":[]");
            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> assertThat(meters.find("http.server.requests.active").longTaskTimers().stream()
                                    .mapToInt(LongTaskTimer::activeTasks)
                                    .sum())
                            .as("requests under way")
                            .isZero());
        }
    }

    @Test
    void chaosNeedsAnOperatorRoleAndASeparateServerFlag() throws Exception {
        UUID tenant = UUID.randomUUID();
        String member = TokenIssuer.shared()
                .token("payment-service")
                .scopes("tenants:act", "ops:monitor", "ops:chaos")
                .claim("azp", "ops-dashboard")
                .bearer();
        String operator = TokenIssuer.shared()
                .token("payment-service")
                .scopes("tenants:act", "ops:monitor", "ops:chaos")
                .claim("azp", "ops-dashboard")
                .claim("ledgerline_roles", List.of("dashboard-operator"))
                .bearer();
        String tenantToken = TokenIssuer.shared()
                .token("payment-service")
                .scopes("ops:chaos")
                .tenant(tenant)
                .bearer();
        assertThat(get("/v1/ops/features", tenant, member).statusCode()).isEqualTo(403);
        assertThat(get("/v1/ops/chaos", tenant, tenantToken).statusCode()).isEqualTo(403);
        var features = get("/v1/ops/features", tenant, operator);
        assertThat(features.statusCode()).isEqualTo(200);
        assertThat(features.body()).contains("\"chaosEnabled\":false");
        assertThat(get("/v1/ops/chaos", tenant, operator).statusCode()).isEqualTo(404);
    }

    private HttpRequest.Builder call(String path, UUID tenant, String token) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(25))
                .header("X-Tenant-Id", tenant.toString())
                .header("Authorization", token);
    }

    private HttpResponse<String> get(String path, UUID tenant, String token) throws Exception {
        return http.send(call(path, tenant, token).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String snapshot(BufferedReader reader) throws Exception {
        for (String line; (line = reader.readLine()) != null; ) {
            if (line.startsWith("data: ")) {
                return line.substring("data: ".length());
            }
        }
        throw new AssertionError("Stream ended before a snapshot was received");
    }
}
