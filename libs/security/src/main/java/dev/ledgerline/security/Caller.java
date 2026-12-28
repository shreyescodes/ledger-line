package dev.ledgerline.security;

import java.util.UUID;

/**
 * Who sent a request, according to their verified token. A controller gets it as a parameter.
 *
 * @param subject the identity provider's id for the person or service, which never changes
 * @param name for people to read, such as {@code asha} or {@code service-account-payment-service}
 * @param client the application the token was issued to
 * @param tenant the tenant this request is for
 */
public record Caller(String subject, String name, String client, UUID tenant) {

    /** With this scope a caller says in {@code X-Tenant-Id} for which tenant a request is. */
    public static final String ANY_TENANT = "tenants:act";

    /** Optional for callers whose token names their tenant; it must then name the same one. */
    public static final String TENANT_HEADER = "X-Tenant-Id";
}
