package dev.ledgerline.payment.adapter.in.scheduling;

import dev.ledgerline.common.metrics.Reading;
import dev.ledgerline.payment.application.PaymentFigures;
import dev.ledgerline.payment.application.PaymentFigures.Open;
import dev.ledgerline.payment.domain.Incident;
import dev.ledgerline.payment.domain.PaymentState;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes what isn't finished: {@code payments_open}, {@code payments_escalated}, {@code
 * payments_oldest_seconds} and {@code payment_incidents_open}.
 *
 * <p>Read from the database, so every instance reports the same numbers for the whole service. In a
 * query, take their maximum and not their sum. And read by a job, not while Prometheus is asking: if
 * the database hangs, all other metrics must still get through.
 */
@Component
class PaymentGauges {

    private static final Duration MAX_AGE = Duration.ofMinutes(1);

    private final PaymentFigures figures;
    private final Clock clock;
    private final Reading<Snapshot> latest;

    PaymentGauges(PaymentFigures figures, Clock clock, MeterRegistry meters) {
        this.figures = figures;
        this.clock = clock;
        this.latest = new Reading<>(clock, MAX_AGE);
        for (PaymentState state : PaymentState.values()) {
            if (!state.isFinal()) {
                register(state, meters);
            }
        }
        for (Incident.Kind kind : Incident.Kind.values()) {
            gauge("payment.incidents.open", now -> now.incidents().getOrDefault(kind, 0))
                    .description("Contradictions that a person has to look at")
                    .tag("kind", kind.name())
                    .register(meters);
        }
    }

    private void register(PaymentState state, MeterRegistry meters) {
        gauge("payments.open", now -> now.in(state).payments())
                .description("Payments that aren't finished")
                .tag("state", state.name())
                .register(meters);
        gauge("payments.oldest", now -> now.age(state).toMillis() / 1_000.0)
                .description("Time since the oldest payment in this state was requested")
                .baseUnit("seconds")
                .tag("state", state.name())
                .register(meters);
        if (state == PaymentState.PSP_UNKNOWN) {
            gauge("payments.escalated", now -> now.in(state).escalated())
                    .description("Payments whose outcome the PSP never told us")
                    .register(meters);
        }
    }

    private Gauge.Builder<PaymentGauges> gauge(String name, ToDoubleFunction<Snapshot> value) {
        return Gauge.builder(name, this, gauges -> gauges.latest.number(value));
    }

    @Scheduled(fixedDelayString = "${payment.gauges.interval}")
    void read() {
        latest.take(() -> new Snapshot(clock.instant(), figures.openPayments(), figures.openIncidents()));
    }

    private record Snapshot(Instant at, Map<PaymentState, Open> payments, Map<Incident.Kind, Integer> incidents) {

        Open in(PaymentState state) {
            return payments.getOrDefault(state, new Open(0, 0, at));
        }

        Duration age(PaymentState state) {
            return Duration.between(in(state).oldest(), at);
        }
    }
}
