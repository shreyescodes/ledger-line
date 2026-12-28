package dev.ledgerline.reconciliation;

import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import dev.ledgerline.testsupport.token.TokenIssuerConfiguration;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * The whole service against a real Postgres, with a fake ledger, payment-service and PSP. It is the
 * morning of 2026-11-10, and nothing runs by itself except for interrupted resolutions. Every class
 * using this shares one Spring context.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@RequiresDocker
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "reconciliation.schedule=-",
            "reconciliation.resolution-interval=PT0.1S",
            "reconciliation.gauges-interval=PT0.1S",
            "reconciliation.retry.first-pause=PT0.001S",
            // Small, so that every step needs more than one chunk.
            "reconciliation.chunk-size=3",
            "reconciliation.inquiries=2"
        })
@Import({
    PostgresWithAppRoleConfiguration.class,
    TokenIssuerConfiguration.class,
    ReconciliationIntegrationTest.Fakes.class
})
@interface ReconciliationIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    class Fakes {

        @Bean
        @Primary
        Clock morningOfNovemberTenth() {
            return Clock.fixed(Instant.parse("2026-11-10T06:00:00Z"), ZoneOffset.UTC);
        }

        @Bean
        InScope.Days daysInScope(DayStore days) {
            return new InScope.Days(days);
        }

        @Bean
        InScope.Reports reportsInScope(ReportStore reports) {
            return new InScope.Reports(reports);
        }

        @Bean
        InScope.Breaks breaksInScope(BreakService breaks) {
            return new InScope.Breaks(breaks);
        }

        @Bean
        Faults faults() {
            return new Faults();
        }

        @Bean
        @Primary
        FakeLedger fakeLedger(Clock clock, Faults faults) {
            return new FakeLedger(clock, faults);
        }

        @Bean
        @Primary
        FakePayments fakePayments(Faults faults) {
            return new FakePayments(faults);
        }

        @Bean
        @Primary
        FakePsp fakePsp(Faults faults) {
            return new FakePsp(faults);
        }
    }
}
