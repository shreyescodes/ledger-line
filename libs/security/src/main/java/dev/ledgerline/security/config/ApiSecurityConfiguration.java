package dev.ledgerline.security.config;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import dev.ledgerline.security.ApiRules;
import dev.ledgerline.security.BodyLimitFilter;
import dev.ledgerline.security.CallerArguments;
import dev.ledgerline.security.CallerFilter;
import dev.ledgerline.security.SecurityProblems;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.DispatcherType;
import java.net.MalformedURLException;
import java.net.URI;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import tools.jackson.databind.json.JsonMapper;

/**
 * For services with an API: {@code @Import} it, set {@code issuer-uri}, {@code jwk-set-uri} and
 * {@code audiences} under {@code spring.security.oauth2.resourceserver.jwt}, and provide the
 * {@link ApiRules}.
 */
@Configuration(proxyBeanMethods = false)
public class ApiSecurityConfiguration {

    private static final int KEY_TIMEOUT_MILLIS = 2_000;
    private static final Duration KEYS_FRESH = Duration.ofMinutes(5);
    private static final Duration KEYS_USABLE_IN_AN_OUTAGE = Duration.ofHours(1);

    @Bean
    SecurityProblems securityProblems(JsonMapper json, MeterRegistry meters) {
        return new SecurityProblems(json, meters);
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, ApiRules rules, SecurityProblems problems) {
        return http.csrf(
                        AbstractHttpConfigurer
                                ::disable) // browsers never send a token by themselves, as they do cookies
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(requests -> {
                    // Spring Boot's error page: the request it is about was already checked.
                    requests.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    // For the container's health check and Prometheus, on the internal network.
                    requests.requestMatchers("/actuator/health/**", "/actuator/prometheus")
                            .permitAll();
                    rules.apply(requests);
                    requests.anyRequest().denyAll();
                })
                .oauth2ResourceServer(tokens -> tokens.jwt(_ -> {})
                        .authenticationEntryPoint(problems)
                        .accessDeniedHandler(problems)
                        .withObjectPostProcessor(failuresGoTo(problems)))
                .exceptionHandling(
                        errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .addFilterAfter(new CallerFilter(problems), AuthorizationFilter.class)
                .addFilterAfter(new BodyLimitFilter(problems), CallerFilter.class)
                .build();
    }

    /** Spring's default handler answers 500 when the keys can't be fetched. */
    private static ObjectPostProcessor<BearerTokenAuthenticationFilter> failuresGoTo(SecurityProblems problems) {
        return new ObjectPostProcessor<>() {
            @Override
            public <F extends BearerTokenAuthenticationFilter> F postProcess(F filter) {
                filter.setAuthenticationFailureHandler(problems);
                return filter;
            }
        };
    }

    /**
     * Checks signature, issuer, audience and lifetime of tokens. Spring Boot's own decoder does too,
     * but it fetches the keys again for every token with an unknown key id, so anyone could make us
     * flood the identity provider. This one limits that, and keeps the last keys through an outage.
     */
    @Bean
    JwtDecoder tokenDecoder(OAuth2ResourceServerProperties properties) throws MalformedURLException {
        OAuth2ResourceServerProperties.Jwt expected = properties.getJwt();
        if (expected.getJwkSetUri() == null
                || expected.getIssuerUri() == null
                || expected.getAudiences().isEmpty()) {
            throw new IllegalStateException(
                    "spring.security.oauth2.resourceserver.jwt needs issuer-uri, jwk-set-uri and audiences");
        }
        JWKSource<SecurityContext> keys = JWKSourceBuilder.<SecurityContext>create(
                        URI.create(expected.getJwkSetUri()).toURL(),
                        new DefaultResourceRetriever(
                                KEY_TIMEOUT_MILLIS, KEY_TIMEOUT_MILLIS, JWKSourceBuilder.DEFAULT_HTTP_SIZE_LIMIT))
                .cache(KEYS_FRESH.toMillis(), JWKSourceBuilder.DEFAULT_CACHE_REFRESH_TIMEOUT)
                .rateLimited(JWKSourceBuilder.DEFAULT_RATE_LIMIT_MIN_INTERVAL)
                .outageTolerant(KEYS_USABLE_IN_AN_OUTAGE.toMillis())
                .build();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSource(keys).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithValidators(List.of(
                new JwtIssuerValidator(expected.getIssuerUri()),
                new JwtClaimValidator<List<String>>(
                        JwtClaimNames.AUD,
                        audience -> audience != null && !Collections.disjoint(audience, expected.getAudiences())))));
        return decoder;
    }

    @Bean
    WebMvcConfigurer callerArguments() {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(new CallerArguments());
            }
        };
    }
}
