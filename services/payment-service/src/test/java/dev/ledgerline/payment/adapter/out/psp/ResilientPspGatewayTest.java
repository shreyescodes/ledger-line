package dev.ledgerline.payment.adapter.out.psp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.equalTo;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.HttpStub;
import dev.ledgerline.payment.HttpStub.Reply;
import dev.ledgerline.payment.adapter.out.psp.ResilientPspGateway.Breaker;
import dev.ledgerline.payment.adapter.out.psp.ResilientPspGateway.Settings;
import dev.ledgerline.payment.application.PspGateway.Submission;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PaymentType;
import dev.ledgerline.payment.domain.PspAnswer;
import dev.ledgerline.payment.domain.TenantId;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Every transition of the circuit breaker, and how each kind of failure is understood. */
class ResilientPspGatewayTest {

    private static final PaymentTerms PAYMENT = PaymentTerms.of(
            new PaymentId(UUID.randomUUID()),
            new TenantId(UUID.randomUUID()),
            PaymentType.TOP_UP,
            null,
            UUID.randomUUID(),
            Money.of(100, "INR"),
            null,
            0,
            Instant.EPOCH);
    private static final Duration LIMIT = Duration.ofMillis(400);
    private static final Duration SLOW = Duration.ofMillis(150);
    private static final Breaker BREAKER =
            new Breaker(10, 4, 50, Duration.ofMillis(100), 80, Duration.ofMillis(300), 2);

    private final HttpStub psp = new HttpStub(_ -> success());
    private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final List<String> transitions = new CopyOnWriteArrayList<>();
    private CircuitBreakerRegistry breakers;

    @AfterEach
    void stop() {
        psp.close();
        threads.shutdownNow();
    }

    // --- the circuit breaker ---

    @Test
    void closedToOpenWhenTooManyCallsFail() {
        ResilientPspGateway gateway = gateway(1, 10);
        submit(gateway, 2);
        psp.behave(_ -> Reply.of(503, "{}"));
        submit(gateway, 1);
        assertThat(state()).as("one failure in three").isEqualTo(State.CLOSED);

        submit(gateway, 1);

        assertThat(state()).as("two failures in four").isEqualTo(State.OPEN);
        assertThat(transitions).containsExactly("CLOSED to OPEN");
        assertThat(gateway.capacity()).isZero();
        int before = psp.requests.size();
        assertThat(gateway.prepare()).as("an open breaker lets nothing through").isEmpty();
        assertThat(psp.requests).hasSize(before);
    }

    @Test
    void closedToOpenWhenCallsAreTooSlow() {
        ResilientPspGateway gateway = gateway(1, 10);
        psp.behave(_ -> success().after(SLOW));

        for (int i = 0; i < 4; i++) {
            assertThat(send(gateway)).as("slow, but it works").isInstanceOf(PspAnswer.Succeeded.class);
        }

        assertThat(state()).isEqualTo(State.OPEN);
        assertThat(transitions).containsExactly("CLOSED to OPEN");
    }

    @Test
    void openToHalfOpenByItselfAfterAWhile() {
        ResilientPspGateway gateway = gateway(1, 10);
        AtomicInteger told = new AtomicInteger();
        gateway.whenItAcceptsPayments(told::incrementAndGet);
        breakOpen(gateway);

        awaitState(State.HALF_OPEN);

        assertThat(transitions).containsExactly("CLOSED to OPEN", "OPEN to HALF_OPEN");
        await("so that queued payments go out").atMost(Duration.ofSeconds(5)).untilAtomic(told, equalTo(1));
        assertThat(gateway.capacity()).isEqualTo(BREAKER.trialCalls());
        try (Submission first = gateway.prepare().orElseThrow();
                Submission second = gateway.prepare().orElseThrow()) {
            assertThat(gateway.prepare()).as("only the trial calls").isEmpty();
            assertThat(first).isNotSameAs(second);
        }
    }

    @Test
    void halfOpenToClosedWhenTheTrialCallsWork() {
        ResilientPspGateway gateway = gateway(1, 10);
        breakOpen(gateway);
        awaitState(State.HALF_OPEN);
        psp.behave(_ -> success());

        submit(gateway, BREAKER.trialCalls());

        assertThat(state()).isEqualTo(State.CLOSED);
        assertThat(transitions).containsExactly("CLOSED to OPEN", "OPEN to HALF_OPEN", "HALF_OPEN to CLOSED");
        assertThat(gateway.capacity()).isEqualTo(10);
    }

    @Test
    void halfOpenToOpenWhenTheTrialCallsFail() {
        ResilientPspGateway gateway = gateway(1, 10);
        breakOpen(gateway);
        awaitState(State.HALF_OPEN);

        submit(gateway, BREAKER.trialCalls());

        assertThat(state()).isEqualTo(State.OPEN);
        assertThat(transitions).containsExactly("CLOSED to OPEN", "OPEN to HALF_OPEN", "HALF_OPEN to OPEN");
    }

    @Test
    void anUnusedPermissionIsGivenBack() {
        ResilientPspGateway gateway = gateway(1, 10);
        breakOpen(gateway);
        awaitState(State.HALF_OPEN);

        // A leak would use up the trial calls, and the breaker could never close again.
        for (int i = 0; i < 10; i++) {
            gateway.prepare().orElseThrow().close();
        }
        psp.behave(_ -> success());
        submit(gateway, BREAKER.trialCalls());

        assertThat(state()).isEqualTo(State.CLOSED);
    }

    @Test
    void aDeclineIsAnAnswerAndNotAFailure() {
        ResilientPspGateway gateway = gateway(3, 10);
        psp.behave(_ -> body("DECLINED"));

        submit(gateway, 10);

        assertThat(state()).isEqualTo(State.CLOSED);
        assertThat(psp.requests).as("and it isn't retried").hasSize(10);
    }

    @Test
    void statusChecksHaveTheirOwnBreaker() {
        ResilientPspGateway gateway = gateway(1, 10);
        breakOpen(gateway);
        psp.behave(_ -> success());
        assertThat(gateway.status(PAYMENT)).isInstanceOf(PspAnswer.Succeeded.class);

        psp.behave(_ -> Reply.of(500, "{}"));
        for (int i = 0; i < 5; i++) {
            gateway.status(PAYMENT);
        }

        assertThat(breakers.circuitBreaker("psp-status").getState()).isEqualTo(State.OPEN);
        int before = psp.requests.size();
        assertThat(gateway.status(PAYMENT)).isInstanceOf(PspAnswer.NoAnswer.class);
        assertThat(psp.requests).hasSize(before);
    }

    @Test
    void publishesItsStateAsAMetric() {
        breakOpen(gateway(1, 10));

        assertThat(meters.get("resilience4j.circuitbreaker.state")
                        .tags("name", "psp-submit", "state", "open")
                        .gauge()
                        .value())
                .isEqualTo(1);
    }

    // --- retries, time limit, bulkhead ---

    @Test
    void retriesUntilThereIsAnAnswer() {
        AtomicInteger calls = new AtomicInteger();
        psp.behave(_ -> calls.incrementAndGet() < 3 ? Reply.of(503, "{}") : success());

        assertThat(send(gateway(3, 10))).isInstanceOf(PspAnswer.Succeeded.class);

        assertThat(psp.requests).hasSize(3);
        assertThat(psp.requests.stream().distinct())
                .as("the same request each time, so the PSP can recognise it")
                .hasSize(1);
    }

    @Test
    void stopsRetryingWhenTheBreakerOpens() {
        ResilientPspGateway gateway = gateway(3, 10);
        psp.behave(_ -> Reply.of(503, "{}"));

        submit(gateway, 2);

        assertThat(state()).isEqualTo(State.OPEN);
        assertThat(psp.requests).as("the breaker opened at the fourth of six").hasSize(4);
    }

    @Test
    void theTimeLimitCoversTheWholeResponse() {
        psp.behave(_ -> success().withBodyAfter(Duration.ofSeconds(5)));

        long start = System.nanoTime();
        PspAnswer answer = send(gateway(1, 10));

        assertThat(answer).isInstanceOf(PspAnswer.NoAnswer.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .as("the headers came at once, the body never")
                .isLessThan(LIMIT.multipliedBy(4));
    }

    @Test
    void onlySoManyPaymentsAtOnce() {
        ResilientPspGateway gateway = gateway(1, 2);

        try (Submission first = gateway.prepare().orElseThrow()) {
            Submission second = gateway.prepare().orElseThrow();
            assertThat(gateway.prepare()).isEmpty();
            assertThat(gateway.capacity()).isZero();

            second.close();
            second.close();

            assertThat(gateway.capacity())
                    .as("closing twice gives back one place")
                    .isEqualTo(1);
            assertThat(first).isNotNull();
        }
    }

    // --- what an answer means (ADR-0006) ---

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "200 | {'paymentId':'%s','status':'SUCCEEDED','pspRef':'p','amount':100,'currency':'INR'} | Succeeded",
                "200 | {'paymentId':'%s','status':'DECLINED','reason':'NO'}                               | Declined",
                "200 | {'paymentId':'%s','status':'PROCESSING'}                                           | Processing",
                "200 | {'paymentId':'%s','status':'SUCCEEDED','pspRef':'p'}                               | NoAnswer",
                "200 | {'paymentId':'%s','status':'EXPLODED'}                                             | NoAnswer",
                "200 | {'paymentId':'3f0c1f9e-0000-7000-8000-000000000001','status':'DECLINED'}           | NoAnswer",
                "200 | {}                                                                                 | NoAnswer",
                "200 | not json                                                                           | NoAnswer",
                "400 | {}                                                                                 | Declined",
                "422 | {}                                                                                 | Declined",
                "409 | {'code':'PAYMENT_ID_REUSED'}                                                       | NoAnswer",
                "401 | {}                                                                                 | NoAnswer",
                "404 | {'code':'PAYMENT_NOT_FOUND'}                                                       | NoAnswer",
                "429 | {}                                                                                 | NoAnswer",
                "500 | {'paymentId':'%s','status':'DECLINED'}                                             | NoAnswer",
                "503 | {}                                                                                 | NoAnswer"
            })
    void understandsTheAnswerToAPayment(int status, String body, String expected) {
        String json = body.replace('\'', '"').replace("%s", PAYMENT.id().toString());
        psp.behave(_ -> Reply.of(status, json));

        assertThat(send(gateway(1, 10)).getClass().getSimpleName()).isEqualTo(expected);
    }

    @Test
    void believesNotFoundOnlyFromThePspItself() {
        ResilientPspGateway gateway = gateway(1, 10);

        psp.behave(_ -> Reply.of(404, "{\"code\":\"PAYMENT_NOT_FOUND\"}"));
        assertThat(gateway.status(PAYMENT)).isInstanceOf(PspAnswer.NotFound.class);

        psp.behave(_ -> Reply.of(404, "{\"error\":\"no such page\"}"));
        assertThat(gateway.status(PAYMENT))
                .as("a wrong address must not cancel payments")
                .isInstanceOf(PspAnswer.NoAnswer.class);
    }

    @Test
    void aRefusedConnectionMeansItWasNeverSent() {
        ResilientPspGateway gateway = gateway(3, 10);
        psp.close();

        assertThat(send(gateway)).isInstanceOf(PspAnswer.NeverSent.class);
    }

    @Test
    void onceItMayHaveBeenSentItStaysThatWay() {
        ResilientPspGateway gateway = gateway(3, 10);
        // The first attempt gets through and fails. After it nobody is listening any more.
        psp.behave(_ -> {
            Thread.ofVirtual().start(psp::close);
            return Reply.of(500, "{}");
        });

        PspAnswer answer = send(gateway);

        assertThat(psp.requests).hasSize(1);
        assertThat(answer)
                .as("the last attempts never got out, but the first may have been executed")
                .isInstanceOf(PspAnswer.NoAnswer.class);
    }

    private ResilientPspGateway gateway(int attempts, int concurrentCalls) {
        Settings settings =
                new Settings(LIMIT, attempts, Duration.ofMillis(20), concurrentCalls, Duration.ZERO, BREAKER);
        breakers = ResilientPspGateway.breakers(settings);
        ResilientPspGateway gateway =
                new ResilientPspGateway(new PspClient(client(psp.url())), threads, settings, breakers, meters);
        breakers.circuitBreaker("psp-submit")
                .getEventPublisher()
                .onStateTransition(
                        event -> transitions.add(event.getStateTransition().getFromState() + " to "
                                + event.getStateTransition().getToState()));
        return gateway;
    }

    /** The PSP settles per account. Under a wrong one, the money would go to somebody else. */
    @Test
    void theTenantIsTheAccountAtThePsp() {
        psp.behave(_ -> success());

        send(gateway(1, 10));

        assertThat(psp.requests.getFirst().body())
                .contains("\"account\":\"" + PAYMENT.tenant() + "\"")
                .contains("\"paymentId\":\"" + PAYMENT.id() + "\"");
    }

    private static RestClient client(URI url) {
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(LIMIT)
                .build();
        return RestClient.builder()
                .baseUrl(url.toString())
                .requestFactory(new JdkClientHttpRequestFactory(http))
                .build();
    }

    private void breakOpen(ResilientPspGateway gateway) {
        psp.behave(_ -> Reply.of(503, "{}"));
        submit(gateway, BREAKER.minimumCalls());
        assertThat(state()).isEqualTo(State.OPEN);
    }

    private State state() {
        return breakers.circuitBreaker("psp-submit").getState();
    }

    /** Waits for the event too. The breaker's timer changes the state first and announces it afterwards. */
    private void awaitState(State expected) {
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(5))
                .until(() -> state() == expected && transitions.getLast().endsWith(" to " + expected));
    }

    private static void submit(ResilientPspGateway gateway, int times) {
        for (int i = 0; i < times; i++) {
            send(gateway);
        }
    }

    private static PspAnswer send(ResilientPspGateway gateway) {
        try (Submission submission = gateway.prepare().orElseThrow()) {
            return submission.send(PAYMENT, Instant.EPOCH);
        }
    }

    private static Reply success() {
        return body("SUCCEEDED");
    }

    private static Reply body(String status) {
        return Reply.of(200, """
                {"paymentId":"%s","status":"%s","pspRef":"psp_1","amount":100,"currency":"INR"}""".formatted(PAYMENT.id(), status));
    }
}
