package dev.ledgerline.security;

import dev.ledgerline.common.tenant.TenantScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Handles each request in the scope of the tenant it names in {@code X-Tenant-Id}. The header is
 * taken at its word; verified tokens replace it.
 */
public final class TenantHeaderFilter extends OncePerRequestFilter {

    public static final String TENANT_HEADER = "X-Tenant-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        UUID tenant = tenant(request);
        if (tenant == null) {
            chain.doFilter(request, response); // the controller refuses a missing or malformed header
            return;
        }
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

    private static UUID tenant(HttpServletRequest request) {
        try {
            String header = request.getHeader(TENANT_HEADER);
            return header == null ? null : UUID.fromString(header);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
