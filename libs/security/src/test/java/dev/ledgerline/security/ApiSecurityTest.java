package dev.ledgerline.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.oauth2.core.authorization.OAuth2AuthorizationManagers.hasScope;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.security.config.ApiSecurityConfiguration;
import dev.ledgerline.testsupport.token.TokenIssuer;
import dev.ledgerline.testsupport.token.TokenIssuerConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.security.oauth2.resourceserver.jwt.audiences=things-service")
@Import(TokenIssuerConfiguration.class)
class ApiSecurityTest {

    private static final String SERVICE = "things-service";
    private static final UUID TENANT = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER_TENANT = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private final TokenIssuer issuer = TokenIssuer.shared();

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private MeterRegistry meters;

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({ApiSecurityConfiguration.class, Things.class})
    static class Service {
        @Bean
        MeterRegistry meters() {
            return new SimpleMeterRegistry();
        }

        @Bean
        ApiRules rules() {
            return requests -> requests.requestMatchers("/open")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/things")
                    .access(hasScope("things:read"))
                    .requestMatchers(HttpMethod.POST, "/things")
                    .access(hasScope("things:write"));
        }
    }

    @RestController
    static class Things {
        @GetMapping("/things")
        Map<String, String> read(@CurrentTenant UUID tenant, Caller caller) {
            return Map.of(
                    "tenant", tenant.toString(),
                    "scope", String.valueOf(TenantScope.current().orElse(null)),
                    "name", caller.name(),
                    "client", caller.client());
        }

        @PostMapping("/things")
        String write(@RequestBody(required = false) String body) {
            return "written: " + (body == null ? 0 : body.length());
        }

        @DeleteMapping("/things")
        String withoutRule() {
            return "deleted";
        }

        @GetMapping("/open")
        String open() {
            return "open, tenant " + TenantScope.current().isPresent();
        }
    }

    @Test
    void aTokenSaysWhoCallsAndForWhichTenant() throws Exception {
        HttpResponse<String> answer = get(reader().tenant(TENANT).name("asha").bearer(), null);

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.body())
                .contains("\"tenant\":\"" + TENANT + "\"")
                .contains("\"scope\":\"" + TENANT + "\"")
                .contains("\"name\":\"asha\"")
                .contains("\"client\":\"tests\"");
    }

    @Test
    void withoutATokenNothingWorks() throws Exception {
        HttpResponse<String> answer = get(null, TENANT.toString());

        assertRefused(answer, 401, "unauthenticated");
        assertThat(answer.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).startsWith("Bearer"));
    }

    @Test
    void aTokenMustBeOursForThisServiceAndStillValid() throws Exception {
        assertRefused(get("Bearer nonsense", null), 401, "unauthenticated");
        assertInvalid(TokenIssuer.Token::forged);
        assertInvalid(token -> token.claim("iss", "http://localhost:1/somebody-else"));
        assertInvalid(token -> token.claim("aud", "another-service"));
        assertInvalid(token -> token.expiredFor(Duration.ofMinutes(2)));
    }

    /** "alg": "none" is the classic forgery: a token that says it needs no signature. */
    @Test
    void anUnsignedTokenIsRefused() throws Exception {
        String[] parts = reader().tenant(TENANT).sign().split("\\.", -1);
        String unsigned = Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));

        assertRefused(get("Bearer " + unsigned + "." + parts[1] + ".", null), 401, "unauthenticated");
    }

    @Test
    void aTokenNeedsTheScopeOfTheEndpoint() throws Exception {
        String reader = reader().tenant(TENANT).bearer();

        HttpResponse<String> refused = send("POST", "/things", reader, null);
        assertRefused(refused, 403, "forbidden");
        assertThat(refused.headers().firstValue("WWW-Authenticate"))
                .hasValueSatisfying(challenge -> assertThat(challenge).contains("insufficient_scope"));

        String writer =
                issuer.token(SERVICE).scopes("things:write").tenant(TENANT).bearer();
        assertThat(send("POST", "/things", writer, null).statusCode()).isEqualTo(200);
    }

    @Test
    void anEndpointWithoutARuleIsClosed() throws Exception {
        String everything = issuer.token(SERVICE)
                .scopes("things:read", "things:write", Caller.ANY_TENANT)
                .tenant(TENANT)
                .bearer();

        assertRefused(send("DELETE", "/things", everything, null), 403, "forbidden");
        assertRefused(send("GET", "/no-such-thing", everything, null), 403, "forbidden");
        assertRefused(send("GET", "/actuator/env", everything, null), 403, "forbidden");
    }

    @Test
    void theHeaderCantChangeTheTokensTenant() throws Exception {
        String mine = reader().tenant(TENANT).bearer();

        assertThat(get(mine, TENANT.toString()).statusCode()).isEqualTo(200);
        assertRefused(get(mine, OTHER_TENANT.toString()), 403, "forbidden");
    }

    /** Not even with the scope for all tenants: a token that names its tenant is for that one. */
    @Test
    void aTokenWithATenantNeverActsForAnother() throws Exception {
        String token = issuer.token(SERVICE)
                .scopes("things:read", Caller.ANY_TENANT)
                .tenant(TENANT)
                .bearer();

        assertRefused(get(token, OTHER_TENANT.toString()), 403, "forbidden");
    }

    @Test
    void onlyWithTheScopeForItACallerPicksTheTenant() throws Exception {
        assertRefused(get(reader().bearer(), TENANT.toString()), 403, "forbidden");

        String anyTenant =
                issuer.token(SERVICE).scopes("things:read", Caller.ANY_TENANT).bearer();
        assertThat(get(anyTenant, TENANT.toString()).body()).contains("\"tenant\":\"" + TENANT + "\"");
        assertThat(get(anyTenant, OTHER_TENANT.toString()).body()).contains("\"tenant\":\"" + OTHER_TENANT + "\"");
        assertRefused(get(anyTenant, null), 400, "tenant-required");
        assertRefused(get(anyTenant, "not-a-uuid"), 400, "tenant-required");
    }

    @Test
    void aTenantClaimThatMakesNoSenseIsNoLicenceToPickOne() throws Exception {
        String token = issuer.token(SERVICE)
                .scopes("things:read", Caller.ANY_TENANT)
                .claim("tenant_id", "acme")
                .bearer();

        assertRefused(get(token, TENANT.toString()), 403, "forbidden");
    }

    @Test
    void theDashboardNeedsARole() throws Exception {
        assertRefused(atTheDashboard("GET"), 403, "forbidden");
        assertRefused(atTheDashboard("GET", "offline_access"), 403, "forbidden");
        assertThat(atTheDashboard("GET", "dashboard-operator").statusCode()).isEqualTo(200);
        assertThat(atTheDashboard("POST", "dashboard-operator").statusCode()).isEqualTo(200);
    }

    @Test
    void aViewerAtTheDashboardMayOnlyLook() throws Exception {
        assertThat(atTheDashboard("GET", "dashboard-viewer").statusCode()).isEqualTo(200);
        assertRefused(atTheDashboard("POST", "dashboard-viewer"), 403, "forbidden");
        assertThat(atTheDashboard("POST", "dashboard-viewer", "dashboard-operator")
                        .statusCode())
                .as("with both roles")
                .isEqualTo(200);
    }

    /** With all scopes, like every token that Keycloak gives the dashboard. */
    private HttpResponse<String> atTheDashboard(String method, String... roles) throws Exception {
        String token = issuer.token(SERVICE)
                .scopes("things:read", "things:write", Caller.ANY_TENANT)
                .claim("azp", "ops-dashboard")
                .claim("ledgerline_roles", List.of(roles))
                .bearer();
        return send(method, "/things", token, TENANT.toString());
    }

    @Test
    void anOpenEndpointHasNoTenant() throws Exception {
        HttpResponse<String> answer = send("GET", "/open", null, TENANT.toString());

        assertThat(answer.statusCode()).isEqualTo(200);
        assertThat(answer.body()).isEqualTo("open, tenant false");
    }

    @Test
    void refusalsAreCounted() throws Exception {
        double before = refusals("forbidden");

        assertRefused(get(reader().bearer(), null), 403, "forbidden");

        assertThat(refusals("forbidden")).isEqualTo(before + 1);
    }

    /** Otherwise anyone could make us flood the identity provider with requests for its keys. */
    @Test
    void unknownKeysDontCauseARequestEach() throws Exception {
        assertThat(get(reader().tenant(TENANT).bearer(), null).statusCode()).isEqualTo(200);
        int before = issuer.keyRequests();
        for (int i = 0; i < 20; i++) {
            String forged = reader().tenant(TENANT).signedWithUnknownKey().bearer();
            assertThat(get(forged, null).statusCode()).isIn(401, 503);
        }

        assertThat(issuer.keyRequests() - before).isLessThanOrEqualTo(2);
        assertThat(get(reader().tenant(TENANT).bearer(), null).statusCode()).isEqualTo(200);
    }

    /** Whether the request says how long it is, or sends one piece after the other. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aBodyHasALimit(boolean saysHowLong) throws Exception {
        String largest = "x".repeat(BodyLimitFilter.MAX_BYTES);

        assertThat(write(largest, saysHowLong).body()).isEqualTo("written: " + BodyLimitFilter.MAX_BYTES);
        assertRefused(write(largest + "x", saysHowLong), 413, "body-too-large");
    }

    private HttpResponse<String> write(String body, boolean saysHowLong) throws Exception {
        HttpRequest.BodyPublisher publisher = saysHowLong
                ? HttpRequest.BodyPublishers.ofString(body)
                : HttpRequest.BodyPublishers.ofInputStream(
                        () -> new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
        String token =
                issuer.token(SERVICE).scopes("things:write").tenant(TENANT).bearer();
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/things"))
                        .header("Authorization", token)
                        .header("Content-Type", "text/plain")
                        .POST(publisher)
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private double refusals(String reason) {
        return Optional.ofNullable(
                        meters.find("api.refused").tag("reason", reason).counter())
                .map(counter -> counter.count())
                .orElse(0.0);
    }

    private TokenIssuer.Token reader() {
        return issuer.token(SERVICE).scopes("things:read");
    }

    private void assertInvalid(UnaryOperator<TokenIssuer.Token> change) throws Exception {
        String token = change.apply(reader().tenant(TENANT)).bearer();
        assertRefused(get(token, null), 401, "unauthenticated");
    }

    private static void assertRefused(HttpResponse<String> answer, int status, String type) {
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(status);
        assertThat(answer.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(answer.body())
                .contains("\"type\":\"urn:ledgerline:problem:" + type + "\"")
                .contains("\"status\":" + status);
    }

    private HttpResponse<String> get(String authorization, String tenantHeader) throws Exception {
        return send("GET", "/things", authorization, tenantHeader);
    }

    private HttpResponse<String> send(String method, String path, String authorization, String tenantHeader)
            throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (tenantHeader != null) {
            request.header(Caller.TENANT_HEADER, tenantHeader);
        }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
