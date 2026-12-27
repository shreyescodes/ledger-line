package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.START;
import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.payment.Shop.json;
import static dev.ledgerline.payment.Shop.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.payment.FakeLedger.Fault;
import dev.ledgerline.payment.HttpStub.Reply;
import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.SystemAccount;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.events.EventSchemas;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/** Takes payments through every way the saga can go, and checks the books at the end. */
@PaymentIntegrationTest
class PaymentSagaIntegrationTest {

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

    @AfterEach
    void behaveAgain() {
        psp.behave();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    // --- the ordinary way ---

    @Test
    void walletPaymentHoldsAsksAndCaptures() {
        JsonNode payment = shop.pay("PAYMENT", shop.alice, shop.chai, 40_000);

        assertThat(status(payment)).isEqualTo("COMPLETED");
        assertThat(payment.get("fee").asLong()).isEqualTo(800);
        assertThat(shop.path(id(payment)))
                .containsExactly("INITIATED", "FUNDS_HELD", "PSP_SUBMITTED", "PSP_CONFIRMED", "POSTED", "COMPLETED");
        assertThat(ledger.balance(shop.alice)).isEqualTo(START - 40_000);
        assertThat(ledger.balance(shop.chai)).isEqualTo(START + 39_200);
        assertThat(ledger.balance(shop.tenant, SystemAccount.FEE_REVENUE)).isEqualTo(800);
        assertThat(ledger.held(shop.alice)).isZero();
    }

    @Test
    void paymentFromOutsideHasNothingToHold() {
        JsonNode payment = shop.pay("PAYMENT", null, shop.chai, 99_999);

        assertThat(shop.path(id(payment)))
                .containsExactly("INITIATED", "PSP_SUBMITTED", "PSP_CONFIRMED", "POSTED", "COMPLETED");
        assertThat(ledger.balance(shop.chai)).isEqualTo(START + 97_999);
        assertThat(ledger.balance(shop.tenant, SystemAccount.PSP_CLEARING)).isEqualTo(-99_999);
    }

    @Test
    void theOtherTypesPostTheirEntries() {
        assertThat(status(shop.pay("TOP_UP", null, shop.alice, 5_000))).isEqualTo("COMPLETED");
        assertThat(status(shop.pay("P2P", shop.alice, shop.bob, 3_000))).isEqualTo("COMPLETED");
        assertThat(status(shop.pay("PAYOUT", shop.chai, null, 2_000))).isEqualTo("COMPLETED");

        assertThat(ledger.balance(shop.alice)).isEqualTo(START + 5_000 - 3_000);
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 3_000);
        assertThat(ledger.balance(shop.chai)).isEqualTo(START - 2_000);
        assertThat(ledger.balance(shop.tenant, SystemAccount.PSP_CLEARING)).isEqualTo(-5_000 + 2_000);
    }

    // --- refused before the PSP is asked ---

    @Test
    void withoutFundsThePspIsNeverAsked() {
        JsonNode payment = shop.pay("P2P", shop.alice, shop.bob, START + 1);

        assertThat(status(payment)).isEqualTo("FAILED");
        assertThat(payment.get("failureCode").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(psp.submissions(id(payment))).isZero();
    }

    @Test
    void theAccountsHaveToFit() {
        UUID dollars = ledger.open(shop.tenant, AccountKind.CUSTOMER_WALLET, "USD", START);
        UUID stranger = new Shop(ledger, port).alice;

        assertThat(failure("P2P", shop.chai, shop.bob)).isEqualTo("PAYER_NOT_ALLOWED");
        assertThat(failure("PAYMENT", shop.alice, shop.bob)).isEqualTo("PAYEE_NOT_ALLOWED");
        assertThat(failure("P2P", shop.alice, dollars)).isEqualTo("CURRENCY_MISMATCH");
        assertThat(failure("P2P", shop.alice, UUID.randomUUID())).isEqualTo("UNKNOWN_ACCOUNT");
        assertThat(failure("P2P", stranger, shop.bob))
                .as("another tenant's account doesn't exist for us")
                .isEqualTo("UNKNOWN_ACCOUNT");
    }

    private String failure(String type, UUID payer, UUID payee) {
        JsonNode payment = shop.pay(type, payer, payee, 100);
        assertThat(status(payment)).isEqualTo("FAILED");
        return payment.get("failureCode").asString();
    }

    // --- the PSP says no, or nothing ---

    @Test
    void aDeclineGivesTheFundsBack() {
        psp.onSubmit(order -> psp.execute(order, "DECLINED"));

        JsonNode payment = shop.pay("P2P", shop.alice, shop.bob, 10_000);

        assertThat(status(payment)).isEqualTo("COMPENSATED");
        assertThat(payment.get("failureCode").asString()).isEqualTo("DECLINED_BY_BANK");
        assertNothingHappened();
    }

    @Test
    void aTimeoutAfterThePspExecutedEndsInSuccess() {
        psp.onSubmit(order -> FakePsp.tooLate(psp.execute(order, "SUCCEEDED")));

        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));

        shop.awaitStatus(payment, "COMPLETED");
        assertThat(shop.path(payment)).contains("PSP_UNKNOWN");
        assertThat(psp.submissions(payment)).as("one try and two retries").isEqualTo(3);
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 10_000);
    }

    /** Invariant I15: "not found" is final only once the PSP can't execute the payment any more. */
    @Test
    void aTimeoutBeforeThePspExecutedIsGivenUpOnlyAfterTheDeadline() {
        psp.onSubmit(_ -> FakePsp.tooLate(FakePsp.ERROR));

        JsonNode answer = shop.pay("P2P", shop.alice, shop.bob, 10_000);
        UUID payment = id(answer);

        assertThat(status(answer)).isEqualTo("PSP_UNKNOWN");
        assertStays(payment, "PSP_UNKNOWN");
        clock.advance(Duration.ofMinutes(5));
        assertStays(payment, "PSP_UNKNOWN");
        assertThat(ledger.held(shop.alice)).as("not released on a guess").isEqualTo(10_000);

        clock.advance(Duration.ofMinutes(1));

        assertThat(shop.awaitStatus(payment, "COMPENSATED").get("failureCode").asString())
                .isEqualTo("NEVER_REACHED_THE_PSP");
        assertNothingHappened();
    }

    @Test
    void aPaymentThatTakesItsTimeIsFollowedUp() {
        psp.onSubmit(order -> psp.execute(order, "PROCESSING"));
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));
        assertStays(payment, "PSP_UNKNOWN");

        psp.payments.replace(payment.toString(), "SUCCEEDED");

        shop.awaitStatus(payment, "COMPLETED");
    }

    @Test
    void anOutcomeThatStaysUnknownIsEscalatedAndKeepsItsHold() {
        psp.onSubmit(_ -> FakePsp.ERROR);
        psp.onStatus(_ -> FakePsp.ERROR);
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));
        shop.awaitStatus(payment, "PSP_UNKNOWN");

        clock.advance(Duration.ofMinutes(30));

        await().atMost(Duration.ofSeconds(10))
                .until(() -> json(shop.get(payment)).get("escalated").asBoolean());
        psp.behave(); // too late, nobody asks any more
        assertStays(payment, "PSP_UNKNOWN");
        assertThat(ledger.held(shop.alice)).isEqualTo(10_000);

        // Reconciliation or a webhook can still settle it.
        String webhook = PspWebhooks.updated(UUID.randomUUID(), payment, "SUCCEEDED", 10_000);
        assertThat(shop.webhook(PspWebhooks.sign(webhook, clock), webhook)).isEqualTo(204);
        shop.awaitStatus(payment, "COMPLETED");
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 10_000);
    }

    @Test
    void aSuccessForAnotherAmountIsNotBelieved() {
        psp.onSubmit(order -> {
            Reply right = psp.execute(order, "SUCCEEDED");
            return Reply.of(200, right.body().replace("10000", "9000"));
        });
        psp.onStatus(id -> Reply.of(200, psp.known(id).body().replace("10000", "9000")));

        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));

        assertStays(payment, "PSP_UNKNOWN");
        assertThat(incidents(payment)).containsExactly("CONTRADICTING_OUTCOME");
        assertThat(ledger.held(shop.alice)).isEqualTo(10_000);
    }

    /** Cutting off the fraction would make it look like the right amount. */
    @Test
    void aSuccessForAFractionIsNotAnAnswer() {
        psp.onSubmit(
                order -> Reply.of(200, psp.execute(order, "SUCCEEDED").body().replace("10000", "10000.5")));
        psp.onStatus(id -> Reply.of(200, psp.known(id).body().replace("10000", "10000.5")));

        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));

        assertStays(payment, "PSP_UNKNOWN");
        assertThat(ledger.held(shop.alice)).isEqualTo(10_000);
    }

    // --- the circuit breaker is open ---

    @Test
    void whileTheBreakerIsOpenPaymentsWaitAndThenGoOut() {
        breaker().transitionToOpenState();

        List<UUID> waiting = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            var response = shop.post("/v1/payments", Shop.newKey(), Shop.body("P2P", shop.alice, shop.bob, 1_000));
            assertThat(response.statusCode()).isEqualTo(202);
            assertThat(status(json(response))).isEqualTo("PENDING_PSP");
            waiting.add(id(json(response)));
        }

        // It half-opens by itself after 0.5 s, and the queue is the trial.
        waiting.forEach(payment -> shop.awaitStatus(payment, "COMPLETED"));
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 5_000);
        assertThat(waiting)
                .allSatisfy(payment -> assertThat(psp.submissions(payment)).isEqualTo(1));
    }

    @Test
    void aPaymentThatWaitedTooLongIsGivenUp() {
        breaker().transitionToForcedOpenState();
        UUID held = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        UUID collected = id(shop.pay("TOP_UP", null, shop.alice, 1_000));

        clock.advance(Duration.ofHours(23));
        assertStays(held, "PENDING_PSP");
        clock.advance(Duration.ofHours(1));

        assertThat(shop.awaitStatus(held, "COMPENSATED").get("failureCode").asString())
                .isEqualTo("PSP_UNAVAILABLE");
        shop.awaitStatus(collected, "FAILED");
        assertThat(psp.submissions(held)).isZero();
        assertNothingHappened();
    }

    // --- the ledger fails, or we do ---

    static Stream<Arguments> faultsAtEveryCall() {
        List<Arguments> all = new ArrayList<>();
        for (String type : List.of("PAYMENT", "TOP_UP")) {
            for (Fault fault : Fault.values()) {
                // More calls than any payment makes, so that every one of them gets its turn.
                for (int call = 0; call < 7; call++) {
                    all.add(Arguments.of(type, fault, call));
                }
            }
        }
        return all.stream();
    }

    /**
     * Whichever call to the ledger goes wrong and however: in the end the payment is made once. The
     * crashes leave the payment as a dead process would, and its lease has to run out first.
     */
    @ParameterizedTest(name = "{0}, {1} at call {2}")
    @MethodSource("faultsAtEveryCall")
    void aFaultAtAnyCallToTheLedgerChangesNothingInTheEnd(String type, Fault fault, int call) {
        boolean fromWallet = type.equals("PAYMENT");
        ledger.failAfter(call, fault);

        UUID payment =
                payThroughFault(type, fromWallet ? shop.alice : null, fromWallet ? shop.chai : shop.alice, 40_000);

        shop.awaitStatus(payment, "COMPLETED");
        assertThat(ledger.postings(payment.toString())).hasSize(1);
        assertThat(psp.submissions(payment)).isEqualTo(1);
        assertThat(ledger.held(shop.alice)).isZero();
        assertThat(ledger.balance(shop.alice)).isEqualTo(fromWallet ? START - 40_000 : START + 40_000);
        assertThat(ledger.balance(shop.chai)).isEqualTo(fromWallet ? START + 39_200 : START);
    }

    /**
     * The funds are held, but we don't hear about it, and by the time we try again the checks would
     * say no. If they counted again, the payment would fail and its hold would stay forever.
     */
    @Test
    void checksThatPassedAreNotRepeatedOnceFundsMayBeHeld() {
        int holding = 2; // after a look at each of the two accounts
        ledger.failAfter(holding, Fault.ANSWER_LOST, () -> ledger.turnInto(shop.bob, AccountKind.SYSTEM));

        UUID payment = payThroughFault("P2P", shop.alice, shop.bob, 10_000);

        shop.awaitStatus(payment, "COMPLETED");
        assertThat(ledger.faults()).isEqualTo(1);
        assertThat(ledger.held(shop.alice)).isZero();
        assertThat(ledger.postings(payment.toString())).hasSize(1);
    }

    /** The same for the way back. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("faults")
    void aFaultWhileReleasingTheHoldChangesNothingInTheEnd(Fault fault) {
        psp.onSubmit(order -> {
            ledger.failAfter(0, fault); // the next call to the ledger is the release
            return psp.execute(order, "DECLINED");
        });

        UUID payment = payThroughFault("P2P", shop.alice, shop.bob, 10_000);

        shop.awaitStatus(payment, "COMPENSATED");
        assertThat(ledger.faults()).isEqualTo(1);
        assertNothingHappened();
    }

    /** The request waits while the payment is stuck, so meanwhile this lets the lease run out. */
    private UUID payThroughFault(String type, UUID payer, UUID payee, long amount) {
        CompletableFuture<JsonNode> request = CompletableFuture.supplyAsync(() -> shop.pay(type, payer, payee, amount));
        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(5))
                .until(() -> request.isDone() || ledger.faults() > 0);
        clock.advance(Duration.ofMinutes(1));
        return id(request.join());
    }

    static Fault[] faults() {
        return Fault.values();
    }

    /** We saved that we would send it, and then died. Nobody knows whether it was sent. */
    @Test
    void aCrashAroundTheSubmissionIsAnUnknownOutcome() {
        breaker().transitionToForcedOpenState();
        UUID sent = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        UUID notSent = id(shop.pay("P2P", shop.alice, shop.bob, 2_000));
        psp.execute(JsonNodes.order(sent, 1_000), "SUCCEEDED");
        jdbc.update("""
                UPDATE payment SET state = 'PSP_SUBMITTED', cause = 'sent to the PSP', next_attempt_at = created_at,
                       valid_until = created_at + interval '5 minutes'
                WHERE id IN (?, ?)
                """, sent, notSent);

        shop.awaitStatus(sent, "COMPLETED");
        assertStays(notSent, "PSP_UNKNOWN");
        assertThat(psp.submissions(sent) + psp.submissions(notSent))
                .as("it only asks, and never sends it again")
                .isZero();

        clock.advance(Duration.ofMinutes(6));
        shop.awaitStatus(notSent, "COMPENSATED");
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 1_000);
        assertThat(ledger.held(shop.alice)).isZero();
    }

    /** The PSP moved the money and the books refuse it. Neither may be undone on a guess. */
    @Test
    void ifTheLedgerRefusesAConfirmedPaymentAPersonDecides() {
        psp.onSubmit(order -> {
            ledger.release(jdbc.queryForObject(
                    "SELECT hold_id FROM payment WHERE id = ?",
                    UUID.class,
                    UUID.fromString(order.get("paymentId").asString())));
            return psp.execute(order, "SUCCEEDED");
        });

        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 10_000));

        clock.advance(Duration.ofMinutes(5));
        assertStays(payment, "PSP_CONFIRMED");
        assertThat(incidents(payment)).containsExactly("LEDGER_REFUSED");
        assertThat(ledger.postings(payment.toString())).isEmpty();
    }

    // --- events ---

    @Test
    void everyResultIsPublishedOnceAndMatchesItsSchema() {
        UUID completed = id(shop.pay("PAYMENT", shop.alice, shop.chai, 40_000));
        UUID failed = id(shop.pay("P2P", shop.alice, shop.bob, START * 2));
        psp.onSubmit(order -> psp.execute(order, "DECLINED"));
        UUID compensated = id(shop.pay("TOP_UP", null, shop.alice, 100));

        assertThat(events(completed)).singleElement().satisfies(event -> {
            assertThat(event).contains("\"type\":\"payment.completed\"").contains("\"fee\":800");
            EventSchemas.assertPublishable(event);
        });
        for (UUID payment : List.of(failed, compensated)) {
            assertThat(events(payment)).singleElement().satisfies(event -> {
                assertThat(event).contains("\"type\":\"payment.failed\"");
                EventSchemas.assertPublishable(event);
            });
        }
    }

    private List<String> events(UUID payment) {
        return jdbc.queryForList(
                "SELECT payload FROM outbox WHERE topic = 'payment.events' AND event_key = ?",
                String.class,
                payment.toString());
    }

    private List<String> incidents(UUID subject) {
        return jdbc.queryForList("SELECT kind FROM incident WHERE subject = ?", String.class, subject);
    }

    private CircuitBreaker breaker() {
        return breakers.circuitBreaker("psp-submit");
    }

    private void assertNothingHappened() {
        assertThat(ledger.balance(shop.alice)).isEqualTo(START);
        assertThat(ledger.balance(shop.bob)).isEqualTo(START);
        assertThat(ledger.held(shop.alice)).isZero();
    }

    /** Long enough for several polls, which run every 50 ms here. */
    private void assertStays(UUID payment, String expected) {
        await().during(Duration.ofMillis(400))
                .atMost(Duration.ofSeconds(2))
                .pollInterval(Duration.ofMillis(50))
                .until(() -> status(json(shop.get(payment))).equals(expected));
    }
}
