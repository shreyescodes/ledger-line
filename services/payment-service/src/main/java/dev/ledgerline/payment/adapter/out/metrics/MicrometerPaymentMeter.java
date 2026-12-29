package dev.ledgerline.payment.adapter.out.metrics;

import dev.ledgerline.payment.application.PaymentMeter;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentOutcome;
import dev.ledgerline.payment.domain.PaymentType;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

/**
 * Publishes {@code payment_duration_seconds}: how long payments took from the request to their final
 * state. Its count is the number of finished payments.
 *
 * <p>The tags have a few fixed values each. No tenants, and no failure codes either, because the PSP
 * can invent new ones: every new value would be a new time series, kept in Prometheus's memory.
 */
@Component
class MicrometerPaymentMeter implements PaymentMeter {

    /** From an answer straight away to a payment that waited for a PSP to come back. */
    private static final Duration[] BUCKETS = Stream.of(
                    "PT0.25S", "PT0.5S", "PT1S", "PT2.5S", "PT5S", "PT10S", "PT30S", "PT1M", "PT5M", "PT15M", "PT1H",
                    "PT6H")
            .map(Duration::parse)
            .toArray(Duration[]::new);

    private final MeterRegistry meters;

    MicrometerPaymentMeter(MeterRegistry meters) {
        this.meters = meters;
        // All of them from the start, at 0. Prometheus sees growth only between two scrapes, so it
        // would miss the first failure if that were also the first time it sees the series.
        for (PaymentType type : PaymentType.values()) {
            for (PaymentOutcome outcome : PaymentOutcome.values()) {
                var _ = timer(type, outcome);
            }
        }
    }

    @Override
    public void finished(Payment payment) {
        timer(payment.terms().type(), payment.outcome()).record(payment.age());
    }

    private Timer timer(PaymentType type, PaymentOutcome outcome) {
        return Timer.builder("payment.duration")
                .description("Time from the request to the final state of a payment")
                .tag("type", type.name())
                .tag("outcome", outcome.name())
                .serviceLevelObjectives(BUCKETS)
                .register(meters);
    }
}
