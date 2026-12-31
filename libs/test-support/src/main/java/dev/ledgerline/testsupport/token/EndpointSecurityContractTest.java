package dev.ledgerline.testsupport.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Calls every endpoint a service has, including those nobody has written yet, to check that none is
 * open by accident. A service's test extends this class.
 */
public abstract class EndpointSecurityContractTest {

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Value("${local.server.port}")
    private int port;

    @Value("${spring.security.oauth2.resourceserver.jwt.audiences}")
    private String service;

    private record Endpoint(String method, String path) {}

    /** All scopes that this service knows. */
    protected abstract String[] scopes();

    /** Endpoints that need no token on purpose, such as {@code POST /psp/webhooks}. */
    protected Set<String> openEndpoints() {
        return Set.of();
    }

    /** Routes whose authorization requires an operator acting for a named tenant. */
    protected Set<String> operatorEndpoints() {
        return Set.of();
    }

    @Test
    public void withoutATokenEveryEndpointAnswers401() {
        assertEveryEndpoint(null, status -> status == 401, "401");
    }

    @Test
    public void aTokenForAnotherServiceIsNoTokenAtAll() {
        String other = TokenIssuer.shared()
                .token("another-service")
                .tenant(UUID.randomUUID())
                .scopes(scopes())
                .bearer();
        assertEveryEndpoint(other, status -> status == 401, "401");
    }

    @Test
    public void withoutAScopeEveryEndpointAnswers403() {
        String powerless = TokenIssuer.shared()
                .token(service)
                .tenant(UUID.randomUUID())
                .scopes("openid")
                .bearer();
        assertEveryEndpoint(powerless, status -> status == 403, "403");
    }

    /** Otherwise the tests above would also pass for an endpoint that nobody can use. */
    @Test
    public void everyEndpointHasARule() {
        String mayDoEverything = TokenIssuer.shared()
                .token(service)
                .tenant(UUID.randomUUID())
                .scopes(scopes())
                .bearer();
        String operator = TokenIssuer.shared().token(service).scopes(scopes()).bearer();
        assertEveryEndpoint(mayDoEverything, operator, status -> status != 401 && status != 403, "neither 401 nor 403");
    }

    private void assertEveryEndpoint(String authorization, Predicate<Integer> expected, String description) {
        assertEveryEndpoint(authorization, authorization, expected, description);
    }

    private void assertEveryEndpoint(
            String authorization, String operator, Predicate<Integer> expected, String description) {
        List<Endpoint> endpoints = endpoints();
        assertThat(endpoints).as("endpoints found").isNotEmpty();
        SoftAssertions.assertSoftly(softly -> {
            for (Endpoint endpoint : endpoints) {
                boolean operatorOnly = operatorEndpoints().contains(endpoint.method() + " " + endpoint.path());
                softly.assertThat(status(endpoint, operatorOnly ? operator : authorization, operatorOnly))
                        .as("%s %s", endpoint.method(), endpoint.path())
                        .matches(expected, description);
            }
        });
    }

    private List<Endpoint> endpoints() {
        return mappings.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType().getName().startsWith("dev.ledgerline"))
                .flatMap(entry -> endpoints(entry.getKey()))
                .filter(endpoint -> !openEndpoints().contains(endpoint.method() + " " + endpoint.path()))
                .distinct()
                .toList();
    }

    private static Stream<Endpoint> endpoints(RequestMappingInfo mapping) {
        return mapping.getPatternValues().stream()
                .flatMap(path -> mapping.getMethodsCondition().getMethods().stream()
                        .map(method -> new Endpoint(method.name(), path)));
    }

    /** With an id that doesn't exist and without a body, so that nothing happens if it is let through. */
    private int status(Endpoint endpoint, String authorization, boolean operatorOnly) {
        String path = endpoint.path().replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .method(endpoint.method(), BodyPublishers.noBody());
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (operatorOnly) {
            request.header("X-Tenant-Id", UUID.randomUUID().toString());
        }
        try {
            HttpResponse<InputStream> response = http.send(request.build(), BodyHandlers.ofInputStream());
            response.body().close();
            return response.statusCode();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
