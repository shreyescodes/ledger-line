package dev.ledgerline.reconciliation.config;

import static org.springframework.security.oauth2.core.authorization.OAuth2AuthorizationManagers.hasScope;

import dev.ledgerline.security.ApiRules;
import dev.ledgerline.security.config.ApiSecurityConfiguration;
import dev.ledgerline.security.config.AuditConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;

/** Which scope each request needs (ADR-0030), and who made each change (ADR-0031). */
@Configuration(proxyBeanMethods = false)
@Import({ApiSecurityConfiguration.class, AuditConfiguration.class})
class SecurityConfiguration {

    @Bean
    ApiRules apiRules() {
        return requests -> requests.requestMatchers(HttpMethod.GET, "/v1/reconciliations/**", "/v1/breaks/**")
                .access(hasScope("reconciliation:read"))
                .requestMatchers(HttpMethod.PUT, "/v1/reconciliations/{date}")
                .access(hasScope("reconciliation:run"))
                .requestMatchers(HttpMethod.POST, "/v1/breaks/{id}/notes")
                .access(hasScope("reconciliation:resolve"))
                .requestMatchers(HttpMethod.PUT, "/v1/breaks/{id}/resolution")
                .access(hasScope("reconciliation:resolve"));
    }
}
