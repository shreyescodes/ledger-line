package dev.ledgerline.testsupport.token;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * A small identity provider for tests: it signs tokens like Keycloak's, publishes its key, and gives
 * services tokens for their client credentials. Any client id and secret will do.
 *
 * <p>The real Keycloak with its real configuration is tested by the smoke test of the Compose stack.
 */
public final class TokenIssuer implements AutoCloseable {

    private static final Duration LIFETIME = Duration.ofMinutes(5);
    private static final Clock CLOCK = Clock.systemUTC();

    private final RSAKey key;
    private final HttpServer server;
    private final AtomicInteger keyRequests = new AtomicInteger();
    private final AtomicInteger tokenRequests = new AtomicInteger();

    private TokenIssuer(RSAKey key, HttpServer server) {
        this.key = key;
        this.server = server;
    }

    /** The one for all tests in this JVM. It is never closed. */
    public static TokenIssuer shared() {
        return Shared.ISSUER;
    }

    /** Created by the first test that needs it. */
    private static final class Shared {
        private static final TokenIssuer ISSUER = start();
    }

    /** A key nobody trusts. */
    private static final class Untrusted {
        private static final RSAKey KEY = newKey();
    }

    /** One of its own, for a test that wants to break it. */
    public static TokenIssuer start() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            TokenIssuer issuer = new TokenIssuer(newKey(), server);
            server.createContext("/jwks", issuer::sendKeys);
            server.createContext("/token", issuer::sendToken);
            server.start();
            return issuer;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static RSAKey newKey() {
        try {
            return new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    public String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    public String keysUrl() {
        return url() + "/jwks";
    }

    public String tokenUrl() {
        return url() + "/token";
    }

    /** The settings that make a service trust this issuer and get its own tokens from it. */
    public Map<String, String> properties() {
        return Map.of(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri", url(),
                "spring.security.oauth2.resourceserver.jwt.jwk-set-uri", keysUrl(),
                "spring.security.oauth2.client.provider.ledgerline.token-uri", tokenUrl());
    }

    public void register(DynamicPropertyRegistry registry) {
        properties().forEach((name, value) -> registry.add(name, () -> value));
    }

    public int keyRequests() {
        return keyRequests.get();
    }

    public int tokenRequests() {
        return tokenRequests.get();
    }

    /** A token for one service, valid from now on. Without a tenant and scopes it allows nothing. */
    public Token token(String audience) {
        return new Token(audience);
    }

    @Override
    public void close() {
        server.stop(0);
    }

    /** Collects what goes into a token. */
    public final class Token {

        private final JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder();
        private RSAKey signingKey = key;
        private String keyId = key.getKeyID();

        private Token(String audience) {
            Instant now = CLOCK.instant();
            claims.issuer(url())
                    .audience(audience)
                    .subject(UUID.randomUUID().toString())
                    .issueTime(Date.from(now))
                    .expirationTime(Date.from(now.plus(LIFETIME)))
                    .claim("azp", "tests");
        }

        public Token tenant(UUID tenant) {
            return claim("tenant_id", tenant.toString());
        }

        public Token name(String name) {
            return claim("preferred_username", name);
        }

        public Token scopes(String... scopes) {
            return claim("scope", String.join(" ", scopes));
        }

        public Token claim(String name, Object value) {
            claims.claim(name, value);
            return this;
        }

        public Token expiredFor(Duration time) {
            Instant end = CLOCK.instant().minus(time);
            claims.issueTime(Date.from(end.minus(LIFETIME))).expirationTime(Date.from(end));
            return this;
        }

        /** Claims to be signed with the issuer's key, but isn't. */
        public Token forged() {
            signingKey = Untrusted.KEY;
            return this;
        }

        /** Signed with a key the issuer never published. */
        public Token signedWithUnknownKey() {
            signingKey = Untrusted.KEY;
            keyId = UUID.randomUUID().toString();
            return this;
        }

        public String sign() {
            try {
                SignedJWT token = new SignedJWT(
                        new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(keyId).build(), claims.build());
                token.sign(new RSASSASigner(signingKey));
                return token.serialize();
            } catch (JOSEException e) {
                throw new IllegalStateException(e);
            }
        }

        /** The value for an {@code Authorization} header. */
        public String bearer() {
            return "Bearer " + sign();
        }
    }

    private void sendKeys(HttpExchange exchange) throws IOException {
        keyRequests.incrementAndGet();
        answer(exchange, 200, new JWKSet(key).toString()); // only the public part
    }

    private void sendToken(HttpExchange exchange) throws IOException {
        tokenRequests.incrementAndGet();
        Map<String, String> form = form(exchange);
        String credentials = exchange.getRequestHeaders().getFirst("Authorization");
        if (!"client_credentials".equals(form.get("grant_type")) || credentials == null) {
            answer(exchange, 400, "{\"error\":\"invalid_request\"}");
            return;
        }
        String client = new String(
                        Base64.getDecoder().decode(credentials.substring("Basic ".length())), StandardCharsets.UTF_8)
                .split(":", -1)[0];
        String scope = form.getOrDefault("scope", "");
        String token = new Token("nobody")
                .name("service-account-" + client)
                .claim("azp", client)
                .claim("aud", audiences(scope))
                .claim("scope", scope)
                .sign();
        answer(
                exchange,
                200,
                "{\"access_token\":\"" + token + "\",\"token_type\":\"Bearer\",\"expires_in\":" + LIFETIME.toSeconds()
                        + ",\"scope\":\"" + scope + "\"}");
    }

    /** As in the Keycloak realm: a scope is only good for the service it belongs to. */
    private static List<String> audiences(String scope) {
        return Arrays.stream(scope.split(" ", -1))
                .map(name -> name.substring(0, Math.max(0, name.indexOf(':'))))
                .map(area -> switch (area) {
                    case "ledger" -> "ledger-service";
                    case "payments" -> "payment-service";
                    case "reconciliation" -> "reconciliation-service";
                    default -> "";
                })
                .filter(service -> !service.isEmpty())
                .distinct()
                .toList();
    }

    private static Map<String, String> form(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> form = new LinkedHashMap<>();
        for (String pair : body.split("&", -1)) {
            int equals = pair.indexOf('=');
            if (equals > 0) {
                form.put(
                        URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
            }
        }
        return form;
    }

    private static void answer(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
