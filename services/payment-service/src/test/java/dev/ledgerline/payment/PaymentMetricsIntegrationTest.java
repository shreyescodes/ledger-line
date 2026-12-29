package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.START;
import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.payment.Shop.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.payment.application.Transactions;
import dev.ledgerline.payment.domain.PaymentOutcome;
import dev.ledgerline.payment.domain.PaymentType;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * What dashboards and alerts are made of. Other tests use the same service, so these look at what
 * changed and not at the numbers themselves.
 */
@PaymentIntegrationTest
class PaymentMetricsIntegrationTest {

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private Transactions transactions;

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private MovableClock clock;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @LocalServerPort
    private int port;

    private Shop shop;

    @BeforeEach
    void open() {
        behaveAgain();
        ledger.clearFault();
        shop = new Shop(ledger, port);
    }

    @AfterEach
    void behaveAgain() {
        psp.behave();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void everyOutcomeIsThereFromTheStart() {
        for (PaymentType type : PaymentType.values()) {
            for (PaymentOutcome outcome : PaymentOutcome.values()) {
                assertThat(finished(type, outcome)).as("%s %s", type, outcome).isNotNull();
            }
        }
    }

    @Test
    void paymentsAreCountedByWhoseNoItWas() {
        long completed = finished(PaymentType.P2P, PaymentOutcome.COMPLETED).count();
        long refused = finished(PaymentType.P2P, PaymentOutcome.REFUSED).count();
        long declined = finished(PaymentType.P2P, PaymentOutcome.DECLINED).count();

        shop.pay("P2P", shop.alice, shop.bob, 1_000);
        shop.pay("P2P", shop.alice, shop.bob, START * 2);
        psp.onSubmit(order -> psp.execute(order, "DECLINED"));
        shop.pay("P2P", shop.alice, shop.bob, 1_000);

        await().untilAsserted(() -> {
            assertThat(finished(PaymentType.P2P, PaymentOutcome.COMPLETED).count())
                    .isEqualTo(completed + 1);
            assertThat(finished(PaymentType.P2P, PaymentOutcome.REFUSED).count())
                    .isEqualTo(refused + 1);
            assertThat(finished(PaymentType.P2P, PaymentOutcome.DECLINED).count())
                    .isEqualTo(declined + 1);
        });
    }

    @Test
    void aPaymentThatWaitedInVainIsAnOutageAndCountsWithItsWholeWait() {
        Timer unavailable = finished(PaymentType.TOP_UP, PaymentOutcome.UNAVAILABLE);
        long before = unavailable.count();
        double hoursBefore = unavailable.totalTime(TimeUnit.HOURS);
        breakers.circuitBreaker("psp-submit").transitionToForcedOpenState();

        UUID payment = id(shop.pay("TOP_UP", null, shop.alice, 1_000));
        shop.awaitStatus(payment, "PENDING_PSP");
        clock.advance(Duration.ofHours(24));

        await().untilAsserted(() -> assertThat(unavailable.count()).isEqualTo(before + 1));
        assertThat(unavailable.totalTime(TimeUnit.HOURS) - hoursBefore).isBetween(24.0, 24.1);
    }

    @Test
    void anAnswerThatComesTwiceCountsOnce() {
        Timer completed = finished(PaymentType.TOP_UP, PaymentOutcome.COMPLETED);
        long before = completed.count();

        UUID payment = id(shop.pay("TOP_UP", null, shop.alice, 1_000));
        String webhook = PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 1_000);
        assertThat(shop.webhook(PspWebhooks.sign(webhook, clock), webhook)).isEqualTo(204);

        await().during(Duration.ofMillis(300))
                .untilAsserted(() -> assertThat(completed.count()).isEqualTo(before + 1));
    }

    @Test
    void whatIsRolledBackIsNotCounted() {
        AtomicInteger counted = new AtomicInteger();

        assertThatThrownBy(() -> transactions.inTransaction(() -> {
                    transactions.afterCommit(counted::incrementAndGet);
                    throw new IllegalStateException("the last statement failed");
                }))
                .hasMessage("the last statement failed");
        assertThat(counted).hasValue(0);

        var _ = transactions.inTransaction(() -> {
            var _ = transactions.inTransaction(() -> {
                transactions.afterCommit(counted::incrementAndGet);
                return null;
            });
            assertThat(counted).as("the outer transaction is still open").hasValue(0);
            return null;
        });
        assertThat(counted).hasValue(1);
    }

    @Test
    void aPaymentThatNobodyKnowsTheEndOfIsVisible() {
        await().until(() -> !Double.isNaN(gauge("payments.open", "state", "PSP_UNKNOWN")));
        double open = gauge("payments.open", "state", "PSP_UNKNOWN");
        double escalated = meters.get("payments.escalated").gauge().value();
        psp.onSubmit(_ -> FakePsp.ERROR);
        psp.onStatus(_ -> FakePsp.ERROR);

        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        shop.awaitStatus(payment, "PSP_UNKNOWN");
        clock.advance(Duration.ofMinutes(30));

        await().untilAsserted(() -> {
            assertThat(gauge("payments.open", "state", "PSP_UNKNOWN")).isEqualTo(open + 1);
            assertThat(gauge("payments.oldest", "state", "PSP_UNKNOWN")).isGreaterThanOrEqualTo(30 * 60);
            assertThat(meters.get("payments.escalated").gauge().value()).isEqualTo(escalated + 1);
        });
        assertThat(json(shop.get(payment)).get("escalated").asBoolean()).isTrue();
    }

    @Test
    void anIncidentIsVisible() {
        await().until(() -> !Double.isNaN(gauge("payment.incidents.open", "kind", "UNKNOWN_PAYMENT")));
        double before = gauge("payment.incidents.open", "kind", "UNKNOWN_PAYMENT");

        String webhook = PspWebhooks.updated(UUID.randomUUID(), UUID.randomUUID(), "SUCCEEDED", 1_000);
        assertThat(shop.webhook(PspWebhooks.sign(webhook, clock), webhook)).isEqualTo(204);

        await().untilAsserted(() -> assertThat(gauge("payment.incidents.open", "kind", "UNKNOWN_PAYMENT"))
                .isEqualTo(before + 1));
    }

    private Timer finished(PaymentType type, PaymentOutcome outcome) {
        return meters.get("payment.duration")
                .tag("type", type.name())
                .tag("outcome", outcome.name())
                .timer();
    }

    private double gauge(String name, String tag, String value) {
        return meters.get(name).tag(tag, value).gauge().value();
    }
}
