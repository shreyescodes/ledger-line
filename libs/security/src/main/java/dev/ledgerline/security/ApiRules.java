package dev.ledgerline.security;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;

/**
 * Says which scope each of a service's endpoints needs. The first matching rule counts, and a
 * request that matches none is refused, so a new endpoint is closed until it gets a rule.
 */
@FunctionalInterface
public interface ApiRules {

    void apply(AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry requests);
}
