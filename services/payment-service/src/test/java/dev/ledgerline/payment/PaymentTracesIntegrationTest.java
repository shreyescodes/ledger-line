package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.testsupport.trace.RecordedSpans.traceId;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.trace.RecordedSpans;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.opentelemetry.api.common.AttributeKey;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/** Everything that is done for a payment is in the trace of the request that created it (ADR-0038). */
@PaymentIntegrationTest
class PaymentTracesIntegrationTest {

    @Autowired
    private RecordedSpans spans;

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private MovableClock clock;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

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
    void theRequestTheWorkTheCallToThePspAndTheEventAreOneTrace() {
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        shop.awaitStatus(payment, "COMPLETED");

        String trace = traceOf(payment);
        await().untilAsserted(() ->
                assertThat(spans.namesIn(trace)).contains("http post /v1/payments", "payment.step", "http post"));
        assertThat(psp.traces(payment))
                .allSatisfy(call -> assertThat(traceId(call)).isEqualTo(traceId(trace)));
        assertThat(traceId(eventOf(payment))).isEqualTo(traceId(trace));
        assertThat(spans.in(trace))
                .filteredOn(span -> !span.getName().startsWith("http post /v1"))
                .as("found by its payment")
                .allSatisfy(span -> assertThat(span.getAttributes().get(AttributeKey.stringKey("paymentId")))
                        .isEqualTo(payment.toString()));
    }

    /** By then the request is long over, and the scheduler takes the payment up again. */
    @Test
    void aPaymentThatWaitedForThePspGoesOnInItsTrace() {
        breakers.circuitBreaker("psp-submit").transitionToForcedOpenState();
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        shop.awaitStatus(payment, "PENDING_PSP");
        clock.advance(Duration.ofHours(1));

        breakers.circuitBreaker("psp-submit").reset();
        shop.awaitStatus(payment, "COMPLETED");

        String trace = traceOf(payment);
        assertThat(psp.traces(payment))
                .isNotEmpty()
                .allSatisfy(call -> assertThat(traceId(call)).isEqualTo(traceId(trace)));
        assertThat(traceId(eventOf(payment))).isEqualTo(traceId(trace));
        await().untilAsserted(() -> assertThat(spans.namesIn(trace))
                .filteredOn("payment.step"::equals)
                .hasSizeGreaterThan(1));
    }

    private String traceOf(UUID payment) {
        return jdbc.queryForObject("SELECT traceparent FROM payment WHERE id = ?", String.class, payment);
    }

    private String eventOf(UUID payment) {
        return jdbc.queryForObject(
                "SELECT traceparent FROM outbox WHERE topic = 'payment.events' AND event_key = ?",
                String.class,
                payment.toString());
    }
}
