package dev.ledgerline.reconciliation.adapter.in.scheduling;

import dev.ledgerline.common.metrics.Reading;
import dev.ledgerline.reconciliation.application.ReconciliationFigures;
import dev.ledgerline.reconciliation.application.ReconciliationFigures.Open;
import dev.ledgerline.reconciliation.domain.Reason;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToDoubleFunction;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Publishes {@code reconciliation_breaks_open}, {@code reconciliation_breaks_oldest_seconds} and
 * {@code reconciliation_reconciled_until_seconds}: the moment up to which every tenant's money is
 * accounted for. If that stops moving, nobody would find breaks any more, and no breaks look good.
 *
 * <p>Every instance reports the same numbers, so take their maximum and not their sum.
 */
@Component
class ReconciliationGauges {

    private static final Duration MAX_AGE = Duration.ofMinutes(2);

    private final ReconciliationFigures figures;
    private final Clock clock;
    private final Reading<Snapshot> latest;

    ReconciliationGauges(ReconciliationFigures figures, Clock clock, MeterRegistry meters) {
        this.figures = figures;
        this.clock = clock;
        this.latest = new Reading<>(clock, MAX_AGE);
        for (Reason reason : Reason.values()) {
            gauge("reconciliation.breaks.open", now -> now.with(reason).breaks())
                    .description("Differences between the PSP's files and the books that aren't resolved")
                    .tag("reason", reason.name())
                    .register(meters);
            gauge("reconciliation.breaks.oldest", now -> now.age(reason).toMillis() / 1_000.0)
                    .description("Time since the oldest unresolved break was found")
                    .baseUnit("seconds")
                    .tag("reason", reason.name())
                    .register(meters);
        }
        gauge("reconciliation.reconciled.until", Snapshot::reconciledUntil)
                .description("Everything before this moment is reconciled, for every tenant, in epoch seconds")
                .baseUnit("seconds")
                .register(meters);
    }

    private Gauge.Builder<ReconciliationGauges> gauge(String name, ToDoubleFunction<Snapshot> value) {
        return Gauge.builder(name, this, gauges -> gauges.latest.number(value));
    }

    @Scheduled(fixedDelayString = "${reconciliation.gauges-interval}")
    void read() {
        latest.take(() -> new Snapshot(clock.instant(), figures.openBreaks(), figures.nextDay()));
    }

    private record Snapshot(Instant at, Map<Reason, Open> breaks, Optional<LocalDate> nextDay) {

        Open with(Reason reason) {
            return breaks.getOrDefault(reason, new Open(0, at));
        }

        Duration age(Reason reason) {
            return Duration.between(with(reason).oldest(), at);
        }

        double reconciledUntil() {
            return nextDay.map(day -> (double) day.atStartOfDay(ZoneOffset.UTC).toEpochSecond())
                    .orElse(Double.NaN);
        }
    }
}
