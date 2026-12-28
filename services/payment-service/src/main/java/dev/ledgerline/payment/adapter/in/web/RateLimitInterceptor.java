package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.payment.application.RateLimiter;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.security.Caller;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Refuses requests of a tenant that sends too many (ADR-0032). It runs after the token was checked and
 * before the body is parsed, so nothing is saved and the same request can be sent again.
 *
 * <p>What our own services and operators do for a tenant doesn't count: a merchant's rush must not
 * hold up reconciliation, and the other way round.
 */
@Component
class RateLimitInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    private final RateLimiter limiter;
    private final MeterRegistry meters;

    RateLimitInterceptor(RateLimiter limiter, MeterRegistry meters) {
        this.limiter = limiter;
        this.meters = meters;
    }

    /** The tenant has used up its requests. */
    static final class TooManyRequests extends RuntimeException {

        private static final long serialVersionUID = 1;

        private final Duration wait;

        TooManyRequests(Duration wait) {
            super("Too many requests. Wait before you send the next one.", null, false, false); // cheap: no stack trace
            this.wait = wait;
        }

        /** For {@code Retry-After}, which has whole seconds: rounded up, so it is never too early. */
        long seconds() {
            return Math.max(1, wait.plusSeconds(1).minusNanos(1).toSeconds());
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/v1/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        Caller.of(request)
                .filter(Caller::ownTenant)
                .flatMap(caller -> limiter.take(new TenantId(caller.tenant())))
                .ifPresent(wait -> {
                    meters.counter("api.refused", "reason", "too-many-requests").increment();
                    throw new TooManyRequests(wait);
                });
        return true;
    }
}
