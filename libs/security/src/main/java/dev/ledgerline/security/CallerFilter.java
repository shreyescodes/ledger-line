package dev.ledgerline.security;

import dev.ledgerline.common.tenant.TenantScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Finds out from the verified token who the {@link Caller} is, and handles the request in the scope
 * of their tenant. It runs last in the security chain, after the scopes were checked.
 */
public final class CallerFilter extends OncePerRequestFilter {

    static final String CALLER = Caller.class.getName();

    private static final String TENANT_CLAIM = "tenant_id";
    private static final String DASHBOARD = "ops-dashboard";
    private static final String ROLES_CLAIM = "ledgerline_roles";
    private static final String OPERATOR = "dashboard-operator";
    private static final String VIEWER = "dashboard-viewer";
    private static final Set<String> READING = Set.of("GET", "HEAD");

    private final SecurityProblems problems;

    public CallerFilter(SecurityProblems problems) {
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token)) {
            // An open endpoint: the rules let nobody else through without a token.
            chain.doFilter(request, response);
            return;
        }
        if (DASHBOARD.equals(token.getToken().getClaimAsString("azp"))) {
            checkRole(token.getToken(), request.getMethod());
        }
        UUID named;
        try {
            String header = request.getHeader(Caller.TENANT_HEADER);
            named = header == null ? null : UUID.fromString(header);
        } catch (IllegalArgumentException e) {
            refuse(request, response, Caller.TENANT_HEADER + " must be a UUID.");
            return;
        }
        UUID own = tenantOf(token.getToken());
        if (own == null && !mayActForAnyTenant(token)) {
            throw new AccessDeniedException("the token names no tenant");
        }
        if (own != null && named != null && !own.equals(named)) {
            throw new AccessDeniedException("the token is for another tenant");
        }
        UUID tenant = own == null ? named : own;
        if (tenant == null) {
            refuse(request, response, "Say in " + Caller.TENANT_HEADER + " for which tenant this is.");
            return;
        }
        request.setAttribute(CALLER, caller(token.getToken(), tenant, own != null));
        inScopeOf(tenant, request, response, chain);
    }

    /**
     * Any user of the realm can sign in at the dashboard, and gets all its scopes. What they may do
     * depends on their role: everything there, only look, or nothing (ADR-0045).
     */
    private static void checkRole(Jwt token, String method) {
        Collection<?> roles = token.getClaim(ROLES_CLAIM) instanceof Collection<?> assigned ? assigned : List.of();
        if (roles.contains(OPERATOR)) {
            return;
        }
        if (!roles.contains(VIEWER)) {
            throw new AccessDeniedException("the dashboard requires the role " + OPERATOR + " or " + VIEWER);
        }
        if (!READING.contains(method)) {
            throw new AccessDeniedException("the role " + VIEWER + " may only look");
        }
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response, String why) throws IOException {
        problems.send(request, response, HttpStatus.BAD_REQUEST, "tenant-required", why);
    }

    /** A claim we can't read is our identity provider's mistake; it must not count as "no claim". */
    private static UUID tenantOf(Jwt token) {
        Object claim = token.getClaim(TENANT_CLAIM);
        if (claim == null) {
            return null;
        }
        try {
            return UUID.fromString(claim.toString());
        } catch (IllegalArgumentException e) {
            throw new AccessDeniedException("the token's tenant isn't a UUID", e);
        }
    }

    private static boolean mayActForAnyTenant(JwtAuthenticationToken token) {
        return token.getAuthorities().stream()
                .anyMatch(authority -> ("SCOPE_" + Caller.ANY_TENANT).equals(authority.getAuthority()));
    }

    private static Caller caller(Jwt token, UUID tenant, boolean ownTenant) {
        String name = token.getClaimAsString("preferred_username");
        String client = token.getClaimAsString("azp");
        return new Caller(
                token.getSubject(),
                name == null ? token.getSubject() : name,
                client == null ? "unknown" : client,
                tenant,
                ownTenant);
    }

    private static void inScopeOf(
            UUID tenant, HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            TenantScope.<Void, Exception>call(tenant, () -> {
                chain.doFilter(request, response);
                return null;
            });
        } catch (ServletException | IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new ServletException(e); // doFilter declares nothing else
        }
    }
}
