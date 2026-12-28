package dev.ledgerline.payment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.security.Caller;
import dev.ledgerline.testsupport.containers.ContainerImages;
import dev.ledgerline.testsupport.token.TokenIssuer;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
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
import org.testcontainers.containers.GenericContainer;

/** The limit over HTTP, with the real Redis: five requests at once, and then one in an hour. */
@PaymentIntegrationTest
@TestPropertySource(
        properties = {"payment.rate-limit.burst=5", "payment.rate-limit.refill=1", "payment.rate-limit.per=PT1H"})
@Import(RateLimitIntegrationTest.Redis.class)
class RateLimitIntegrationTest {

    private static final int BURST = 5;

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private MeterRegistry meters;

    @LocalServerPort
    private int port;

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    private Shop shop;

    @TestConfiguration(proxyBeanMethods = false)
    static class Redis {

        @Bean
        GenericContainer<?> redis() {
            return new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(6379);
        }

        @Bean
        DynamicPropertyRegistrar redisUrl(GenericContainer<?> redis) {
            return registry -> registry.add(
                    "payment.rate-limit.redis", () -> "redis://" + redis.getHost() + ":" + redis.getFirstMappedPort());
        }
    }

    @BeforeEach
    void open() {
        shop = new Shop(ledger, port);
    }

    @Test
    void afterTheBurstPaymentsAreRefusedAndLeaveNoTrace() {
        for (int i = 0; i < BURST; i++) {
            shop.pay("P2P", shop.alice, shop.bob, 100);
        }
        double before = refused();

        HttpResponse<String> answer =
                shop.post("/v1/payments", Shop.newKey(), Shop.body("P2P", shop.alice, shop.bob, 100));

        assertThat(answer.statusCode()).isEqualTo(429);
        assertThat(answer.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(Shop.json(answer).get("type").asString()).isEqualTo("urn:ledgerline:problem:too-many-requests");
        assertThat(answer.headers().firstValueAsLong("Retry-After").orElseThrow())
                .as("seconds until the next one")
                .isBetween(3_500L, 3_600L);
        assertThat(refused() - before).isEqualTo(1);
        assertThat(meters.get("payment.rate.limit.without.redis").counter().count())
                .as("all of it was counted in Redis")
                .isZero();
    }

    @Test
    void nobodyElseIsHeldUp() throws Exception {
        for (int i = 0; i < BURST; i++) {
            assertThat(shop.get("/v1/payments/" + UUID.randomUUID()).statusCode())
                    .isEqualTo(404);
        }
        assertThat(shop.get("/v1/payments/" + UUID.randomUUID()).statusCode()).isEqualTo(429);

        assertThat(new Shop(ledger, port)
                        .get("/v1/payments/" + UUID.randomUUID())
                        .statusCode())
                .as("another tenant")
                .isEqualTo(404);
        for (int i = 0; i <= BURST; i++) {
            assertThat(asReconciliation("/v1/payments/unresolved"))
                    .as("our own service, for the same tenant")
                    .isEqualTo(200);
        }
        assertThat(shop.webhook("t=1,v1=nonsense", "{}"))
                .as("the PSP isn't a tenant")
                .isNotEqualTo(429);
    }

    private int asReconciliation(String path) throws Exception {
        String token = TokenIssuer.shared()
                .token("payment-service")
                .scopes("payments:settle", Caller.ANY_TENANT)
                .bearer();
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", token)
                .header(Caller.TENANT_HEADER, shop.tenant.toString())
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private double refused() {
        return meters.counter("api.refused", "reason", "too-many-requests").count();
    }
}
