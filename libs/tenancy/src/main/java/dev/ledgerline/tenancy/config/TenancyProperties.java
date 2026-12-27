package dev.ledgerline.tenancy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code tenancy.*} settings. */
@ConfigurationProperties("tenancy")
public record TenancyProperties(EveryTenantRole everyTenant) {

    public TenancyProperties {
        if (everyTenant == null) {
            throw new IllegalArgumentException("tenancy.every-tenant.username and password are required");
        }
    }

    /**
     * The role for work across tenants (ADR-0029). It uses the same database as {@code spring.datasource}.
     *
     * @param username its name; never the service's own role
     * @param password its password
     * @param poolSize connections at most; enough for the jobs that can run at the same time
     */
    public record EveryTenantRole(
            String username,
            String password,
            @DefaultValue("4") int poolSize) {

        /** Without the password, so it can't end up in a log. */
        @Override
        public String toString() {
            return "EveryTenantRole[username=" + username + ", poolSize=" + poolSize + "]";
        }
    }
}
