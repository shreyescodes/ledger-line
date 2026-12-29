package dev.ledgerline.observability;

import dev.ledgerline.common.trace.Traces;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/**
 * What all services have in common, besides the settings in {@code observability.yaml}. An
 * auto-configuration, so that no service can forget to import it.
 */
@AutoConfiguration(after = OpenTelemetryTracingAutoConfiguration.class)
class ObservabilityAutoConfiguration {

    @Bean
    Traces traces(Tracer tracer, Propagator propagator, ObservationRegistry observations) {
        return new MicrometerTraces(tracer, propagator, observations);
    }

    @Bean
    LogContextSpanProcessor logContextSpanProcessor() {
        return new LogContextSpanProcessor();
    }

    /**
     * Prometheus and the health checks call every few seconds. They would bury the requests of our
     * callers in traces, and make averages look good.
     */
    @Bean
    ObservationPredicate onlyRequestsOfCallers() {
        return (_, context) -> !(context instanceof ServerRequestObservationContext request
                && request.getCarrier().getRequestURI().startsWith("/actuator"));
    }
}
