package dev.ledgerline.security;

import jakarta.servlet.ServletRequest;
import java.util.Optional;
import java.util.UUID;

/**
 * Who sent a request, according to their verified token. A controller gets it as a parameter.
 *
 * @param subject the identity provider's id for the person or service, which never changes
 * @param name for people to read, such as {@code asha} or {@code service-account-payment-service}
 * @param client the application the token was issued to
 * @param tenant the tenant this request is for
 * @param ownTenant whether the token itself names the tenant, as those of a tenant's own applications
 *     do. Otherwise this is one of our services or people, who said for whom they act.
 */
public record Caller(String subject, String name, String client, UUID tenant, boolean ownTenant) {

    /** With this scope a caller says in {@code X-Tenant-Id} for which tenant a request is. */
    public static final String ANY_TENANT = "tenants:act";

    /** Optional for callers whose token names their tenant; it must then name the same one. */
    public static final String TENANT_HEADER = "X-Tenant-Id";

    /** Who sent this request; empty at an endpoint that is open to everyone. */
    public static Optional<Caller> of(ServletRequest request) {
        return Optional.ofNullable((Caller) request.getAttribute(CallerFilter.CALLER));
    }
}
