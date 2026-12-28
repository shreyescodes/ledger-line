package dev.ledgerline.security;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import tools.jackson.databind.json.JsonMapper;

/**
 * Refuses requests with the same kind of answer as the rest of the API (RFC 9457). Spring's own
 * handlers set the status and the {@code WWW-Authenticate} header (RFC 6750); this adds the body.
 *
 * <p>Refusals are counted, and never logged with the token.
 */
public final class SecurityProblems
        implements AuthenticationEntryPoint, AuthenticationFailureHandler, AccessDeniedHandler {

    private static final Logger LOG = LoggerFactory.getLogger(SecurityProblems.class);

    private final BearerTokenAuthenticationEntryPoint challenge = new BearerTokenAuthenticationEntryPoint();
    private final BearerTokenAccessDeniedHandler denial = new BearerTokenAccessDeniedHandler();
    private final JsonMapper json;
    private final MeterRegistry meters;

    public SecurityProblems(JsonMapper json, MeterRegistry meters) {
        this.json = json;
        this.meters = meters;
    }

    /** No token. */
    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
            throws IOException {
        challenge.commence(request, response, e);
        send(request, response, HttpStatus.UNAUTHORIZED, "unauthenticated", "This needs a valid access token.");
    }

    /** A token that isn't valid, or one that can't be checked because we have no keys. */
    @Override
    public void onAuthenticationFailure(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException e) throws IOException {
        if (e instanceof AuthenticationServiceException) {
            // The caller did nothing wrong, and a 401 would make it throw away a good token.
            LOG.warn("Can't check tokens: {}", e.getMessage());
            send(
                    request,
                    response,
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "tokens-not-checked",
                    "Access tokens can't be checked right now. Try again later.");
        } else {
            commence(request, response, e);
        }
    }

    /** A valid token that isn't enough for this request. */
    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
            throws IOException {
        denial.handle(request, response, e);
        LOG.info("Refused {} {} to {}", request.getMethod(), request.getRequestURI(), caller(request));
        send(request, response, HttpStatus.FORBIDDEN, "forbidden", "This access token doesn't allow that.");
    }

    void send(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String type, String detail)
            throws IOException {
        meters.counter("api.refused", "reason", type).increment();
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(URI.create("urn:ledgerline:problem:" + type));
        problem.setInstance(URI.create(request.getRequestURI()));
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem);
    }

    /** The application and the user's id. Names aren't logged. */
    private static String caller(HttpServletRequest request) {
        return request.getUserPrincipal() instanceof JwtAuthenticationToken token
                ? token.getToken().getClaimAsString("azp") + ", user " + token.getName()
                : "nobody";
    }
}
