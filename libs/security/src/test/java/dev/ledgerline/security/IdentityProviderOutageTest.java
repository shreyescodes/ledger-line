package dev.ledgerline.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.oauth2.core.authorization.OAuth2AuthorizationManagers.hasScope;

import com.sun.net.httpserver.HttpServer;
import dev.ledgerline.security.config.ApiSecurityConfiguration;
import dev.ledgerline.security.config.ServiceTokenConfiguration;
import dev.ledgerline.testsupport.token.TokenIssuer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/** Each test starts a small service of its own, because it breaks the service's identity provider. */
class IdentityProviderOutageTest {

    private static final UUID TENANT = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({ApiSecurityConfiguration.class, ServiceTokenConfiguration.class, Things.class})
    static class Service {
        @Bean
        MeterRegistry meters() {
            return new SimpleMeterRegistry();
        }

        @Bean
        ObservationRegistry observations() {
            return ObservationRegistry.create();
        }

        @Bean
        ApiRules rules() {
            return requests -> requests.requestMatchers("/things").access(hasScope("things:read"));
        }
    }

    @RestController
    static class Things {
        @GetMapping("/things")
        String read() {
            return "things";
        }
    }

    private static ConfigurableApplicationContext service(TokenIssuer issuer) {
        SpringApplication application = new SpringApplication(Service.class);
        List<String> arguments = new ArrayList<>(List.of(
                "--server.port=0",
                "--spring.security.oauth2.resourceserver.jwt.audiences=things-service",
                "--spring.security.oauth2.client.registration.ledger.provider=ledgerline",
                "--spring.security.oauth2.client.registration.ledger.client-id=things-service",
                "--spring.security.oauth2.client.registration.ledger.client-secret=secret",
                "--spring.security.oauth2.client.registration.ledger.authorization-grant-type=client_credentials",
                "--spring.security.oauth2.client.registration.ledger.scope=ledger:read,tenants:act"));
        issuer.properties().forEach((name, value) -> arguments.add("--" + name + "=" + value));
        return application.run(arguments.toArray(String[]::new));
    }

    private static ResponseEntity<String> call(ConfigurableApplicationContext service, String bearer) {
        return RestClient.create()
                .get()
                .uri("http://localhost:" + service.getEnvironment().getProperty("local.server.port") + "/things")
                .header("Authorization", bearer)
                .retrieve()
                .onStatus(_ -> true, (_, _) -> {})
                .toEntity(String.class);
    }

    private static String bearer(TokenIssuer issuer) {
        return issuer.token("things-service")
                .tenant(TENANT)
                .scopes("things:read")
                .bearer();
    }

    /** A 401 would tell the caller to throw away a good token, and a 500 would hide what is wrong. */
    @Test
    void withoutKeysTokensCantBeCheckedButCallersMayTryAgain() {
        TokenIssuer issuer = TokenIssuer.start();
        try (ConfigurableApplicationContext service = service(issuer)) {
            issuer.close();

            ResponseEntity<String> answer = call(service, bearer(issuer));

            assertThat(answer.getStatusCode().value()).isEqualTo(503);
            assertThat(answer.getBody()).contains("urn:ledgerline:problem:tokens-not-checked");
        }
    }

    @Test
    void knownKeysStayUsableDuringAnOutage() {
        TokenIssuer issuer = TokenIssuer.start();
        try (ConfigurableApplicationContext service = service(issuer)) {
            assertThat(call(service, bearer(issuer)).getStatusCode().value()).isEqualTo(200);
            issuer.close();

            assertThat(call(service, bearer(issuer)).getStatusCode().value()).isEqualTo(200);
            // An unknown key makes the service ask for new ones, which fails; that isn't an outage of ours.
            String forged = issuer.token("things-service")
                    .tenant(TENANT)
                    .scopes("things:read")
                    .signedWithUnknownKey()
                    .bearer();
            assertThat(call(service, forged).getStatusCode().value()).isEqualTo(401);
        }
    }

    @Test
    void aServiceReusesItsTokenUntilItIsRefused() throws Exception {
        List<String> received = new CopyOnWriteArrayList<>();
        AtomicInteger status = new AtomicInteger(200);
        HttpServer ledger = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ledger.createContext("/", exchange -> {
            received.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(status.get(), -1);
            exchange.close();
        });
        ledger.start();
        try (TokenIssuer issuer = TokenIssuer.start();
                ConfigurableApplicationContext service = service(issuer)) {
            RestClient client = client(service, ledger);

            assertThat(send(client)).isEqualTo(200);
            assertThat(send(client)).isEqualTo(200);
            assertThat(issuer.tokenRequests()).isEqualTo(1);
            assertThat(received).hasSize(2).allMatch(header -> header.startsWith("Bearer "));

            status.set(401);
            assertThat(send(client)).isEqualTo(401);
            status.set(200);
            assertThat(send(client)).isEqualTo(200);
            assertThat(issuer.tokenRequests()).isEqualTo(2);
        } finally {
            ledger.stop(0);
        }
    }

    /** The clients of our services treat I/O errors as "unavailable, try again", which is right here too. */
    @Test
    void withoutATokenNothingIsSent() throws Exception {
        AtomicInteger received = new AtomicInteger();
        HttpServer ledger = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        ledger.createContext("/", exchange -> {
            received.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        ledger.start();
        TokenIssuer issuer = TokenIssuer.start();
        try (ConfigurableApplicationContext service = service(issuer)) {
            issuer.close();
            RestClient client = client(service, ledger);

            assertThatThrownBy(() -> send(client))
                    .isInstanceOf(ResourceAccessException.class)
                    .hasMessageContaining("no token for calls to ledger");
            assertThat(received).hasValue(0);
        } finally {
            ledger.stop(0);
        }
    }

    private static RestClient client(ConfigurableApplicationContext service, HttpServer target) {
        return RestClient.builder()
                .baseUrl("http://localhost:" + target.getAddress().getPort())
                .requestInterceptor(service.getBean(ServiceTokens.class).to("ledger"))
                .build();
    }

    private static int send(RestClient client) {
        return client.get()
                .uri("/v1/anything")
                .retrieve()
                .onStatus(_ -> true, (_, _) -> {})
                .toBodilessEntity()
                .getStatusCode()
                .value();
    }
}
