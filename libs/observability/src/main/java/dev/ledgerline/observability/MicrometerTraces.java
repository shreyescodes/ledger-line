package dev.ledgerline.observability;

import dev.ledgerline.common.trace.Traces;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.ReceiverContext;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/** A saved trace is read like the headers of a request: its sender just happens to be ourselves. */
final class MicrometerTraces implements Traces {

    private static final String HEADER = "traceparent";

    private final Tracer tracer;
    private final Propagator propagator;
    private final ObservationRegistry observations;

    MicrometerTraces(Tracer tracer, Propagator propagator, ObservationRegistry observations) {
        this.tracer = tracer;
        this.propagator = propagator;
        this.observations = observations;
    }

    @Override
    public String current() {
        TraceContext context = tracer.currentTraceContext().context();
        if (context == null) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        propagator.inject(context, headers, Map::put);
        return headers.get(HEADER);
    }

    @Override
    public <T> T call(String trace, String step, Supplier<T> work) {
        if (trace == null) {
            return Observation.createNotStarted(step, observations).observe(work);
        }
        ReceiverContext<Map<String, String>> saved = new ReceiverContext<>(Map::get);
        saved.setCarrier(Map.of(HEADER, trace));
        return Observation.createNotStarted(step, () -> saved, observations).observe(work);
    }
}
