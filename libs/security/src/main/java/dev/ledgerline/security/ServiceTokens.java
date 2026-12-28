package dev.ledgerline.security;

import java.io.IOException;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;

/**
 * Tokens for calls to our other services. The service asks the identity provider for them in its own
 * name (client credentials), keeps each until shortly before it expires, and drops one that is
 * answered with 401.
 */
public final class ServiceTokens {

    /** Tokens belong to the service itself, whoever's request it is working on. */
    private static final Authentication SELF =
            new AnonymousAuthenticationToken("self", "self", AuthorityUtils.createAuthorityList("ROLE_SERVICE"));

    private final OAuth2AuthorizedClientManager clients;
    private final OAuth2AuthorizedClientService tokens;

    public ServiceTokens(OAuth2AuthorizedClientManager clients, OAuth2AuthorizedClientService tokens) {
        this.clients = clients;
        this.tokens = tokens;
    }

    /**
     * Adds a token to each request.
     *
     * @param registration its name under {@code spring.security.oauth2.client.registration}
     */
    public ClientHttpRequestInterceptor to(String registration) {
        OAuth2ClientHttpRequestInterceptor addToken = new OAuth2ClientHttpRequestInterceptor(clients);
        addToken.setClientRegistrationIdResolver(_ -> registration);
        addToken.setPrincipalResolver(_ -> SELF);
        addToken.setAuthorizationFailureHandler(OAuth2ClientHttpRequestInterceptor.authorizationFailureHandler(tokens));
        return (request, body, execution) -> {
            try {
                return addToken.intercept(request, body, execution);
            } catch (OAuth2AuthorizationException e) {
                // Nothing was sent. To the caller that is the same as an unreachable service.
                throw new IOException("no token for calls to " + registration, e);
            }
        };
    }
}
