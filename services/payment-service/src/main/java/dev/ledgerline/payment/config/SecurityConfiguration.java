package dev.ledgerline.payment.config;

import static org.springframework.security.oauth2.core.authorization.OAuth2AuthorizationManagers.hasScope;

import dev.ledgerline.security.ApiRules;
import dev.ledgerline.security.config.ApiSecurityConfiguration;
import dev.ledgerline.security.config.AuditConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;

/** Which scope each request needs (ADR-0030), and who made each change (ADR-0031). {@code payments:settle} is for reconciliation-service. */
@Configuration(proxyBeanMethods = false)
@Import({ApiSecurityConfiguration.class, AuditConfiguration.class})
class SecurityConfiguration {

    @Bean
    ApiRules apiRules() {
        return requests -> requests
                // The PSP has no token; its webhooks are signed (ADR-0022).
                .requestMatchers(HttpMethod.POST, "/psp/webhooks")
                .permitAll()
                .requestMatchers(HttpMethod.PUT, "/v1/payments/{id}/settlement")
                .access(hasScope("payments:settle"))
                .requestMatchers(HttpMethod.GET, "/v1/payments", "/v1/payments/unresolved")
                .access(hasScope("payments:settle"))
                .requestMatchers(
                        HttpMethod.GET,
                        "/v1/payments/{id}",
                        "/v1/payments/recent",
                        "/v1/payments/feed",
                        "/v1/payment-addresses",
                        "/v1/payment-addresses/{id}",
                        "/v1/collect-requests",
                        "/v1/collect-requests/{id}")
                .access(hasScope("payments:read"))
                .requestMatchers(
                        HttpMethod.POST,
                        "/v1/payments",
                        "/v1/payments/{id}/refunds",
                        "/v1/payment-addresses",
                        "/v1/collect-requests",
                        "/v1/collect-requests/{id}/approve",
                        "/v1/collect-requests/{id}/decline")
                .access(hasScope("payments:write"))
                .requestMatchers(HttpMethod.GET, "/v1/ops/features", "/v1/ops/metrics")
                .access(hasScope("ops:monitor"))
                .requestMatchers(HttpMethod.GET, "/v1/ops/chaos")
                .access(hasScope("ops:chaos"))
                .requestMatchers(HttpMethod.PUT, "/v1/ops/chaos")
                .access(hasScope("ops:chaos"))
                .requestMatchers(HttpMethod.DELETE, "/v1/payment-addresses/{id}")
                .access(hasScope("payments:write"));
    }
}
