package dev.ledgerline.psp.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.psp.domain.Behaviour;
import dev.ledgerline.psp.domain.Behaviour.Fault;
import dev.ledgerline.psp.domain.Behaviour.Outcome;
import dev.ledgerline.psp.domain.PaymentKind;
import dev.ledgerline.psp.domain.PaymentOrder;
import dev.ledgerline.psp.domain.PaymentStatus;
import dev.ledgerline.psp.domain.PspEvent;
import dev.ledgerline.psp.domain.PspEvent.PaymentChanged;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PspSimulatorTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-02T14:00:00Z");
    private static final Behaviour.Webhooks DELIVERED = Behaviour.Webhooks.DELIVERED;

    private final List<PspEvent> sent = Collections.synchronizedList(new ArrayList<>());
    private final List<Runnable> waiting = new ArrayList<>();
    private final PspSimulator psp = new PspSimulator(
            (event, delay) -> sent.add(event),
            (delay, task) -> waiting.add(task),
            UUID::randomUUID,
            Clock.fixed(NOW, ZoneOffset.UTC),
            new Random(1),
            15_000);

    @Test
    void executesAPaymentIdOnlyOnce() throws Exception {
        PaymentOrder order = order(NOW.plusSeconds(60));

        List<Callable<Reply>> requests = Collections.nCopies(50, () -> psp.submit(order));
        List<Reply> replies = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var reply : pool.invokeAll(requests)) {
                replies.add(reply.get());
            }
        }

        assertThat(replies).containsOnly(new Reply.Answer(psp.payments().getFirst()));
        assertThat(psp.payments()).hasSize(1);
        assertThat(sent).hasSize(1);
    }

    @Test
    void refusesAnIdThatIsReusedForSomethingElse() throws Exception {
        PaymentOrder order = order(NOW.plusSeconds(60));
        psp.submit(order);

        assertThat(psp.submit(new PaymentOrder(
                        ACCOUNT, order.paymentId(), order.kind(), Money.of(999, "INR"), order.validUntil())))
                .isEqualTo(new Reply.Conflict());
        assertThat(psp.submit(new PaymentOrder(
                        ACCOUNT, order.paymentId(), order.kind(), order.amount(), NOW.plusSeconds(600))))
                .as("a later deadline is still the same payment")
                .isInstanceOf(Reply.Answer.class);
    }

    @Test
    void executesNothingAfterTheDeadline() throws Exception {
        psp.submit(order(NOW));
        psp.submit(order(NOW.minusMillis(1)));

        assertThat(psp.payments())
                .extracting(payment -> payment.status() + " " + payment.reason())
                .containsExactlyInAnyOrder("SUCCEEDED null", "DECLINED EXPIRED");
    }

    @ParameterizedTest
    @EnumSource(value = Fault.class, names = "NONE", mode = EnumSource.Mode.EXCLUDE)
    void aFaultHidesWhetherThePaymentWasExecuted(Fault fault) throws Exception {
        PaymentOrder order = order(NOW.plusSeconds(60));
        psp.behave(behaviour(Outcome.SUCCEED, fault, 1, DELIVERED));

        assertThat(psp.submit(order)).isNotInstanceOf(Reply.Answer.class);
        assertThat(psp.payments()).hasSize(fault.executes() ? 1 : 0);
        assertThat(psp.status(order.paymentId()))
                .isInstanceOf(fault.executes() ? Reply.Answer.class : Reply.NotFound.class);

        assertThat(psp.submit(order)).as("the fault was only for one request").isInstanceOf(Reply.Answer.class);
        assertThat(psp.payments()).hasSize(1);
    }

    @Test
    void aPartialOutageHitsOnlySomeRequests() throws Exception {
        Behaviour normal = Behaviour.NORMAL;
        psp.behave(new Behaviour(
                normal.outcome(),
                Duration.ZERO,
                Duration.ZERO,
                Fault.ERROR_BEFORE,
                30,
                null,
                Fault.NONE,
                DELIVERED,
                Duration.ZERO));

        for (int i = 0; i < 1_000; i++) {
            psp.submit(order(NOW.plusSeconds(60)));
        }

        // The random numbers are seeded, so this is the same number every time.
        assertThat(psp.payments()).hasSizeBetween(650, 750);
    }

    @Test
    void aPaymentCanTakeItsTime() throws Exception {
        PaymentOrder order = order(NOW.plusSeconds(60));
        psp.behave(behaviour(Outcome.PROCESS_THEN_DECLINE, Fault.NONE, null, DELIVERED));

        psp.submit(order);
        assertThat(psp.payments().getFirst().status()).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(sent).isEmpty();

        psp.behave(Behaviour.NORMAL);
        assertThat(waiting).hasSize(1);
        waiting.getFirst().run();
        assertThat(psp.payments().getFirst().status())
                .as("it keeps the outcome it started with")
                .isEqualTo(PaymentStatus.DECLINED);
        assertThat(claims()).containsExactly("DECLINED");
    }

    @Test
    void webhooksCanGoWrongInEveryWay() throws Exception {
        assertThat(claimsWith(Behaviour.Webhooks.DELIVERED)).containsExactly("SUCCEEDED");
        assertThat(claimsWith(Behaviour.Webhooks.LOST)).isEmpty();
        assertThat(claimsWith(Behaviour.Webhooks.OUT_OF_ORDER)).containsExactly("SUCCEEDED", "PROCESSING");
        assertThat(claimsWith(Behaviour.Webhooks.CONTRADICTORY)).containsExactly("SUCCEEDED", "DECLINED");
        assertThat(claimsWith(Behaviour.Webhooks.DUPLICATED)).containsExactly("SUCCEEDED", "SUCCEEDED");
        assertThat(sent.stream().map(PspEvent::id).distinct())
                .as("the same event twice, not two events")
                .hasSize(1);
        assertThat(psp.payments()).allMatch(payment -> payment.status() == PaymentStatus.SUCCEEDED);
    }

    @Test
    void onlyASuccessfulPayInCanBeChargedBack() throws Exception {
        PaymentOrder payIn = order(NOW.plusSeconds(60));
        PaymentOrder onUs =
                new PaymentOrder(ACCOUNT, UUID.randomUUID(), PaymentKind.ON_US, payIn.amount(), payIn.validUntil());
        psp.submit(payIn);
        psp.submit(onUs);
        sent.clear();

        var chargeback = psp.chargeBack(payIn.paymentId());

        assertThat(chargeback.amount()).isEqualTo(payIn.amount());
        assertThat(chargeback.fee()).isEqualTo(Money.of(15_000, "INR"));
        assertThat(sent).singleElement().isInstanceOf(PspEvent.ChargedBack.class);
        assertThat(psp.chargeBack(payIn.paymentId()))
                .as("a payment is charged back once")
                .isEqualTo(chargeback);
        assertThatThrownBy(() -> psp.chargeBack(onUs.paymentId())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> psp.chargeBack(UUID.randomUUID())).isInstanceOf(IllegalArgumentException.class);
    }

    private List<String> claimsWith(Behaviour.Webhooks webhooks) throws InterruptedException {
        sent.clear();
        psp.behave(behaviour(Outcome.SUCCEED, Fault.NONE, null, webhooks));
        psp.submit(order(NOW.plusSeconds(60)));
        return claims();
    }

    private List<String> claims() {
        return sent.stream()
                .map(event -> ((PaymentChanged) event).status().name())
                .toList();
    }

    private static Behaviour behaviour(Outcome outcome, Fault fault, Integer times, Behaviour.Webhooks webhooks) {
        return new Behaviour(
                outcome, Duration.ZERO, Duration.ZERO, fault, 100, times, Fault.NONE, webhooks, Duration.ZERO);
    }

    private static PaymentOrder order(Instant validUntil) {
        return new PaymentOrder(ACCOUNT, UUID.randomUUID(), PaymentKind.PAY_IN, Money.of(10_000, "INR"), validUntil);
    }
}
