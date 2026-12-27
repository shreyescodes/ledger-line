package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.START;
import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.payment.Shop.json;
import static dev.ledgerline.payment.Shop.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.common.webhook.WebhookSignature;
import dev.ledgerline.payment.FakeLedger.Fault;
import dev.ledgerline.payment.HttpStub.Reply;
import dev.ledgerline.payment.domain.SystemAccount;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/** What the PSP tells us by itself: who may, what it changes, and what it doesn't (ADR-0022). */
@PaymentIntegrationTest
class WebhookIntegrationTest {

    private static final long FEE = 15_000;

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
        psp.behave();
        ledger.clearFault();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        shop = new Shop(ledger, port);
    }

    // --- who may ---

    @Test
    void refusesWhatThePspDidNotSign() {
        UUID payment = unknownPayment();
        String body = PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 10_000);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        Instant now = clock.instant();

        assertThat(shop.webhook(null, body)).isEqualTo(401);
        assertThat(shop.webhook("t=1,v1=00", body)).isEqualTo(401);
        assertThat(shop.webhook(WebhookSignature.sign("a-secret-that-somebody-has-guessed", now, bytes), body))
                .isEqualTo(401);
        assertThat(shop.webhook(PspWebhooks.sign(body, clock), body.replace("SUCCEEDED", "DECLINED ")))
                .as("signed, and changed on the way")
                .isEqualTo(401);
        assertThat(shop.webhook(WebhookSignature.sign(PspWebhooks.SECRET, now.minusSeconds(301), bytes), body))
                .as("recorded, and sent again later")
                .isEqualTo(401);

        assertThat(status(json(shop.get(payment)))).isEqualTo("PSP_UNKNOWN");
        assertThat(handled(payment)).isZero();
    }

    @Test
    void acceptsTheOldSecretWhileItIsBeingReplaced() {
        UUID payment = unknownPayment();
        String body = PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 10_000);

        assertThat(shop.webhook(
                        WebhookSignature.sign(
                                PspWebhooks.OLD_SECRET, clock.instant(), body.getBytes(StandardCharsets.UTF_8)),
                        body))
                .isEqualTo(204);

        shop.awaitStatus(payment, "COMPLETED");
    }

    @Test
    void refusesWhatItCannotRead() {
        String id = UUID.randomUUID().toString();
        for (String body : List.of(
                "not json",
                "{}",
                "null",
                "{\"id\":\"%s\",\"type\":\"payment.updated\"}".formatted(id),
                "{\"id\":\"%s\",\"type\":\"payment.updated\",\"paymentId\":\"%s\",\"status\":\"MAYBE\"}"
                        .formatted(id, id),
                "{\"id\":\"%s\",\"type\":\"payment.updated\",\"paymentId\":\"%s\",\"status\":\"SUCCEEDED\"}"
                        .formatted(id, id),
                PspWebhooks.chargeback(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), -5, 0))) {
            assertThat(shop.webhook(PspWebhooks.sign(body, clock), body))
                    .as(body)
                    .isEqualTo(400);
        }
        String huge = " ".repeat(70_000);
        assertThat(shop.webhook(PspWebhooks.sign(huge, clock), huge)).isEqualTo(413);
    }

    @Test
    void acceptsTypesItDoesNotKnow() {
        assertThat(send("{\"id\":\"%s\",\"type\":\"payer.sneezed\",\"paymentId\":\"%s\"}"
                        .formatted(UUID.randomUUID(), UUID.randomUUID())))
                .isEqualTo(204);
    }

    // --- what it changes ---

    @Test
    void settlesAnUnknownOutcomeEitherWay() {
        UUID succeeded = unknownPayment();
        UUID declined = unknownPayment();

        send(PspWebhooks.updated(UUID.randomUUID(), succeeded, "SUCCEEDED", 10_000));
        send(PspWebhooks.updated(UUID.randomUUID(), declined, "DECLINED", 10_000));

        shop.awaitStatus(succeeded, "COMPLETED");
        shop.awaitStatus(declined, "COMPENSATED");
        assertThat(ledger.balance(shop.alice)).isEqualTo(START - 10_000);
        assertThat(ledger.held(shop.alice)).isZero();
    }

    @Test
    void theSameEventManyTimesAtOnceCountsOnce() throws Exception {
        UUID payment = unknownPayment();
        String body = PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 10_000);

        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var answers = pool.invokeAll(IntStream.range(0, 20)
                    .mapToObj(_ -> (Callable<Integer>) () -> send(body))
                    .toList());
            for (var answer : answers) {
                assertThat(answer.get()).isEqualTo(204);
            }
        }

        shop.awaitStatus(payment, "COMPLETED");
        assertThat(handled(payment)).isEqualTo(1);
        assertThat(ledger.postings(payment.toString())).hasSize(1);
        assertThat(incidents(payment)).isEmpty();
    }

    @Test
    void lateNewsChangesNothing() {
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));
        List<String> path = shop.path(payment);

        send(PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 10_000));
        send(PspWebhooks.updated(UUID.randomUUID(), payment, "PROCESSING", 10_000));

        assertThat(shop.path(payment)).isEqualTo(path);
        assertThat(incidents(payment)).isEmpty();
    }

    /** The webhook often overtakes the answer to our request. */
    @Test
    void aWebhookThatOvertakesTheAnswerIsNoProblem() {
        psp.onSubmit(order -> {
            UUID payment = UUID.fromString(order.get("paymentId").asString());
            send(PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 10_000));
            return psp.execute(order, "SUCCEEDED");
        });

        for (int i = 0; i < 5; i++) {
            JsonNode payment = shop.pay("P2P", shop.alice, shop.bob, 10_000);

            assertThat(status(payment)).isEqualTo("COMPLETED");
            assertThat(ledger.postings(payment.get("id").asString())).hasSize(1);
            assertThat(incidents(id(payment))).isEmpty();
        }
        assertThat(ledger.balance(shop.alice)).isEqualTo(START - 50_000);
        assertThat(ledger.held(shop.alice)).isZero();
    }

    /** The payment is finished while we are still trying to send it. Then our failure is no news. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aWebhookSettlesAPaymentWhoseAnswerNeverComes(CapturedOutput log) {
        psp.onSubmit(order -> {
            UUID payment = UUID.fromString(order.get("paymentId").asString());
            psp.execute(order, "SUCCEEDED");
            send(PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 10_000));
            shop.awaitStatus(payment, "COMPLETED");
            return Reply.of(500, "{}");
        });

        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));

        shop.awaitStatus(payment, "COMPLETED");
        assertThat(shop.path(payment)).doesNotContain("PSP_UNKNOWN");
        assertThat(ledger.postings(payment.toString())).hasSize(1);
        assertThat(log).doesNotContain("got stuck");
    }

    // --- what doesn't add up (invariant I14) ---

    @Test
    void aContradictionIsLeftToAPerson() {
        UUID completed = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));
        psp.onSubmit(order -> psp.execute(order, "DECLINED"));
        UUID compensated = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));

        for (int i = 0; i < 3; i++) {
            send(PspWebhooks.updated(UUID.randomUUID(), completed, "DECLINED", 10_000));
            send(PspWebhooks.updated(UUID.randomUUID(), compensated, "SUCCEEDED", 10_000));
        }

        assertThat(status(json(shop.get(completed)))).isEqualTo("COMPLETED");
        assertThat(status(json(shop.get(compensated)))).isEqualTo("COMPENSATED");
        assertThat(incidents(completed)).as("one problem, one incident").containsExactly("CONTRADICTING_OUTCOME");
        assertThat(incidents(compensated)).containsExactly("CONTRADICTING_OUTCOME");
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 10_000);
    }

    @Test
    void aPaymentWeDoNotHaveIsAnIncident() {
        UUID nobodys = UUID.randomUUID();

        send(PspWebhooks.updated(UUID.randomUUID(), nobodys, "SUCCEEDED", 10_000));

        assertThat(incidents(nobodys)).containsExactly("UNKNOWN_PAYMENT");
    }

    // --- chargebacks (DOMAIN.md E5) ---

    @Test
    void aChargebackTakesThePaymentAndTheFeeFromTheMerchant() {
        UUID payment = id(shop.pay("PAYMENT", null, shop.chai, 99_999));
        UUID chargeback = UUID.randomUUID();

        // Delivered twice, and then once more as a new event.
        String first = PspWebhooks.chargeback(UUID.randomUUID(), chargeback, payment, 99_999, FEE);
        send(first);
        send(first);
        send(PspWebhooks.chargeback(UUID.randomUUID(), chargeback, payment, 99_999, FEE));

        awaitChargeback(chargeback, "POSTED");
        assertThat(ledger.balance(shop.chai)).isEqualTo(START + 97_999 - 99_999 - FEE);
        assertThat(ledger.balance(shop.tenant, SystemAccount.PSP_CLEARING)).isEqualTo(-99_999 + 99_999 + FEE);
        assertThat(ledger.postings(chargeback.toString())).hasSize(2);
        assertThat(json(shop.get(payment)).get("chargedBackAmount").asLong()).isEqualTo(99_999);
        assertThat(incidents(payment)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void aFaultWhilePostingAChargebackChangesNothingInTheEnd(int call) {
        for (Fault fault : Fault.values()) {
            UUID payment = id(shop.pay("PAYMENT", null, shop.chai, 10_000));
            long before = ledger.balance(shop.chai);
            UUID chargeback = UUID.randomUUID();
            // Knowing the clearing account already, it makes two calls: the chargeback and the fee.
            ledger.failAfter(call, fault);

            send(PspWebhooks.chargeback(UUID.randomUUID(), chargeback, payment, 10_000, 500));
            await().atMost(Duration.ofSeconds(10)).until(() -> ledger.faults() == 1);
            clock.advance(Duration.ofMinutes(1));

            awaitChargeback(chargeback, "POSTED");
            assertThat(ledger.balance(shop.chai)).as(fault.name()).isEqualTo(before - 10_500);
            ledger.clearFault();
        }
    }

    @Test
    void aChargebackWaitsForItsPayment() {
        psp.onSubmit(order -> psp.execute(order, "PROCESSING"));
        UUID payment = id(shop.pay("PAYMENT", null, shop.chai, 10_000));
        UUID chargeback = UUID.randomUUID();
        send(PspWebhooks.chargeback(UUID.randomUUID(), chargeback, payment, 10_000, 0));
        assertThat(ledger.postings(chargeback.toString())).isEmpty();

        psp.payments.replace(payment.toString(), "SUCCEEDED");

        awaitChargeback(chargeback, "POSTED");
        assertThat(ledger.balance(shop.chai)).isEqualTo(START - 200);
        assertThat(ledger.postings(chargeback.toString()))
                .as("no fee, no entry for it")
                .hasSize(1);
    }

    @Test
    void chargebacksTheBooksCannotTakeAreLeftToAPerson() {
        UUID topUp = id(shop.pay("TOP_UP", null, shop.alice, 10_000));
        UUID payment = id(shop.pay("PAYMENT", null, shop.chai, 10_000));
        psp.onSubmit(order -> psp.execute(order, "DECLINED"));
        UUID declined = id(shop.pay("PAYMENT", null, shop.chai, 10_000));
        long before = ledger.balance(shop.chai);

        assertNeedsReview(topUp, 10_000);
        assertNeedsReview(declined, 10_000);
        assertNeedsReview(payment, 10_001);

        assertThat(ledger.balance(shop.chai)).isEqualTo(before);
        assertThat(ledger.balance(shop.alice)).isEqualTo(START + 10_000);
    }

    /** The PSP takes the money either way, so it is posted. Somebody has to get it back. */
    @Test
    void refundedAndChargedBackIsPostedAndReported() {
        UUID payment = id(shop.pay("PAYMENT", null, shop.chai, 10_000));
        assertThat(shop.refund(payment, Shop.newKey(), 4_000).statusCode()).isEqualTo(201);
        UUID chargeback = UUID.randomUUID();

        send(PspWebhooks.chargeback(UUID.randomUUID(), chargeback, payment, 10_000, 0));

        awaitChargeback(chargeback, "POSTED");
        assertThat(incidents(payment)).containsExactly("REFUNDED_AND_CHARGED_BACK");
        assertThat(shop.refund(payment, Shop.newKey(), 1).statusCode())
                .as("nothing is left to refund")
                .isEqualTo(422);
    }

    private void assertNeedsReview(UUID payment, long amount) {
        UUID chargeback = UUID.randomUUID();
        send(PspWebhooks.chargeback(UUID.randomUUID(), chargeback, payment, amount, FEE));
        awaitChargeback(chargeback, "NEEDS_REVIEW");
        assertThat(incidents(payment)).containsExactly("CHARGEBACK_NOT_POSTED");
        assertThat(ledger.postings(chargeback.toString())).isEmpty();
    }

    /** A wallet payment of 10000 whose outcome only a webhook will tell. */
    private UUID unknownPayment() {
        psp.onSubmit(order -> psp.execute(order, "PROCESSING"));
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));
        shop.awaitStatus(payment, "PSP_UNKNOWN");
        return payment;
    }

    private int send(String body) {
        return shop.webhook(PspWebhooks.sign(body, clock), body);
    }

    private void awaitChargeback(UUID chargeback, String state) {
        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(20))
                .until(
                        () -> jdbc.queryForList("SELECT state FROM chargeback WHERE id = ?", String.class, chargeback),
                        List.of(state)::equals);
    }

    private int handled(UUID payment) {
        return jdbc.queryForObject("SELECT count(*) FROM webhook_event WHERE payment_id = ?", Integer.class, payment);
    }

    private List<String> incidents(UUID subject) {
        return jdbc.queryForList("SELECT kind FROM incident WHERE subject = ?", String.class, subject);
    }
}
