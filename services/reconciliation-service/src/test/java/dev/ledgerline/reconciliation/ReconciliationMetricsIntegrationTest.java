package dev.ledgerline.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.reconciliation.application.ReconciliationService;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** What dashboards, alerts and traces are made of. Other tests leave breaks behind, so these count from there. */
@ReconciliationIntegrationTest
class ReconciliationMetricsIntegrationTest {

    /** Before the days of all other tests, so this tenant is the one that is furthest behind. */
    private static final LocalDate DAY = LocalDate.parse("1969-01-06");

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePayments payments;

    @Autowired
    private FakePsp psp;

    @Autowired
    private Faults faults;

    @Autowired
    private ReconciliationService reconciliation;

    private Company acme;

    @BeforeEach
    void open() {
        acme = new Company(ledger, payments, psp);
    }

    @Test
    void anOpenBreakIsVisible() {
        await().until(() -> !Double.isNaN(open("MISSING_IN_LEDGER")));
        double before = open("MISSING_IN_LEDGER");
        LocalDate day = LocalDate.parse("2026-11-02");
        acme.deliver(day, Company.unannounced(1_000));

        assertThat(reconciliation.reconcile(acme.tenant, day)).isTrue();

        await().untilAsserted(() -> assertThat(open("MISSING_IN_LEDGER")).isEqualTo(before + 1));
    }

    @Test
    void theTenantThatIsFurthestBehindCounts() {
        acme.deliver(DAY);
        assertThat(reconciliation.reconcile(acme.tenant, DAY)).isTrue();
        awaitReconciledUntil(DAY.plusDays(1));

        // No file for the next day.
        assertThatThrownBy(() -> reconciliation.reconcile(acme.tenant, DAY.plusDays(1)))
                .hasMessage("the PSP has no settlement file for 1969-01-07 yet");
        await().during(Duration.ofMillis(300))
                .untilAsserted(() -> assertThat(reconciledUntil()).isEqualTo(startOf(DAY.plusDays(1))));

        acme.deliver(DAY.plusDays(1));
        assertThat(reconciliation.reconcile(acme.tenant, DAY.plusDays(1))).isTrue();
        awaitReconciledUntil(DAY.plusDays(2));
    }

    /** Some calls are made by many threads at once. All of them are part of the same run. */
    @Test
    void aRunIsOneTrace() {
        LocalDate day = LocalDate.parse("2026-11-02");
        acme.topUp(day, acme.alice, 1_000);
        acme.deliver(day, Company.unannounced(1_000), Company.unannounced(2_000));
        faults.clear();

        assertThat(reconciliation.reconcile(acme.tenant, day)).isTrue();

        assertThat(faults.traces())
                .hasSizeGreaterThan(5)
                .doesNotContainNull()
                .containsOnly(faults.traces().getFirst());
    }

    private void awaitReconciledUntil(LocalDate day) {
        await().untilAsserted(() -> assertThat(reconciledUntil()).isEqualTo(startOf(day)));
    }

    private static double startOf(LocalDate day) {
        return day.atStartOfDay(ZoneOffset.UTC).toEpochSecond();
    }

    private double open(String reason) {
        return meters.get("reconciliation.breaks.open")
                .tag("reason", reason)
                .gauge()
                .value();
    }

    private double reconciledUntil() {
        return meters.get("reconciliation.reconciled.until").gauge().value();
    }
}
