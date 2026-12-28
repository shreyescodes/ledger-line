package dev.ledgerline.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.Payment.Effect;
import dev.ledgerline.payment.domain.PaymentException.InvalidPayment;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class PaymentTest {

    private static final Instant NOW = Instant.parse("2026-11-02T14:00:00Z");
    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID CHAI = UUID.randomUUID();
    private static final Money AMOUNT = Money.of(30_000, "INR");
    private static final PspAnswer.Definite YES = new PspAnswer.Succeeded("psp_1", AMOUNT);
    private static final PspAnswer.Definite NO = new PspAnswer.Declined("DECLINED_BY_BANK");

    @Test
    void theOrdinaryWayKeepsItsHoldAndItsReferences() {
        Payment done = in(PaymentState.COMPLETED);

        assertThat(done.holdId()).isNotNull();
        assertThat(done.pspRef()).isEqualTo("psp_1");
        assertThat(done.transactionId()).isNotNull();
        assertThat(done.nextAttemptAt()).isNull();
    }

    @Test
    void everyStateCanBeReachedAndEveryPathEnds() {
        Set<PaymentState> reached = EnumSet.of(PaymentState.INITIATED);
        Deque<PaymentState> open = new ArrayDeque<>(reached);
        while (!open.isEmpty()) {
            open.pop().next().stream().filter(reached::add).forEach(open::push);
        }

        assertThat(reached).containsExactlyInAnyOrder(PaymentState.values());
        assertThat(PaymentState.values())
                .filteredOn(PaymentState::isFinal)
                .containsExactlyInAnyOrder(PaymentState.COMPLETED, PaymentState.COMPENSATED, PaymentState.FAILED);
    }

    @Test
    void refusesTransitionsThatDoNotExist() {
        assertThatThrownBy(() -> in(PaymentState.INITIATED).completed(NOW)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> in(PaymentState.COMPLETED).failed("X", "x", NOW))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> in(PaymentState.PSP_UNKNOWN).queued("x", NOW))
                .as("the PSP may have it, so it mustn't be sent as if it were new")
                .isInstanceOf(IllegalStateException.class);
    }

    /** Invariant I15: what an answer may do depends on what we know already. */
    @ParameterizedTest
    @CsvSource({
        "INITIATED,     CONTRADICTS, CONTRADICTS",
        "FUNDS_HELD,    CONTRADICTS, CONTRADICTS",
        "PENDING_PSP,   CONTRADICTS, CONTRADICTS",
        "PSP_SUBMITTED, APPLIES,     APPLIES",
        "PSP_UNKNOWN,   APPLIES,     APPLIES",
        "PSP_CONFIRMED, KNOWN,       CONTRADICTS",
        "POSTED,        KNOWN,       CONTRADICTS",
        "COMPLETED,     KNOWN,       CONTRADICTS",
        "COMPENSATING,  CONTRADICTS, KNOWN",
        "COMPENSATED,   CONTRADICTS, KNOWN",
        "FAILED,        CONTRADICTS, KNOWN"
    })
    void anAnswerAppliesRepeatsOrContradicts(PaymentState state, Effect success, Effect decline) {
        Payment payment = in(state);

        assertThat(payment.effectOf(YES)).isEqualTo(success);
        assertThat(payment.effectOf(NO)).isEqualTo(decline);
        if (success != Effect.APPLIES) {
            assertThatThrownBy(() -> payment.answered(YES, "test", NOW)).isInstanceOf(IllegalStateException.class);
        }
    }

    @ParameterizedTest
    @EnumSource(PaymentState.class)
    void aSuccessForAnotherAmountNeverApplies(PaymentState state) {
        Payment payment = in(state);

        assertThat(payment.effectOf(new PspAnswer.Succeeded("psp_1", Money.of(29_999, "INR"))))
                .isEqualTo(Effect.CONTRADICTS);
        assertThat(payment.effectOf(new PspAnswer.Succeeded("psp_1", Money.of(30_000, "USD"))))
                .isEqualTo(Effect.CONTRADICTS);
    }

    @Test
    void aFailureReleasesFundsOnlyIfThereAreAny() {
        Payment held = in(PaymentState.PSP_UNKNOWN).answered(NO, "test", NOW);
        Payment fromOutside = Payment.initiated(terms(PaymentType.PAYMENT, null, CHAI))
                .submitted(NOW, NOW)
                .answered(NO, "test", NOW);

        assertThat(held.state()).isEqualTo(PaymentState.COMPENSATING);
        assertThat(held.compensated(NOW).failureCode()).isEqualTo("DECLINED_BY_BANK");
        assertThat(fromOutside.state()).isEqualTo(PaymentState.FAILED);
    }

    @Test
    void neverHeardOfItIsFinalOnlyAfterTheDeadlineAndTheMargin() {
        Payment payment = in(PaymentState.PSP_UNKNOWN);
        Duration margin = Duration.ofMinutes(1);
        Instant end = payment.validUntil().plus(margin);

        assertThat(payment.pspCanNoLongerExecute(end, margin)).isFalse();
        assertThat(payment.pspCanNoLongerExecute(end.plusMillis(1), margin)).isTrue();
        assertThat(in(PaymentState.INITIATED).pspCanNoLongerExecute(end, margin))
                .isFalse();
    }

    @Test
    void theOutcomeSaysWhoseNoItWas() {
        assertThat(in(PaymentState.COMPLETED).outcome()).isEqualTo(PaymentOutcome.COMPLETED);
        assertThat(in(PaymentState.FAILED).outcome()).isEqualTo(PaymentOutcome.REFUSED);
        assertThat(in(PaymentState.COMPENSATED).outcome()).isEqualTo(PaymentOutcome.DECLINED);

        for (String code : List.of("PSP_UNAVAILABLE", "NEVER_REACHED_THE_PSP", "NEVER_SETTLED_BY_THE_PSP", "EXPIRED")) {
            Payment neverHappened = in(PaymentState.PSP_UNKNOWN)
                    .answered(new PspAnswer.Declined(code), "test", NOW)
                    .compensated(NOW);
            assertThat(neverHappened.outcome()).as(code).isEqualTo(PaymentOutcome.UNAVAILABLE);
        }
        assertThatThrownBy(() -> in(PaymentState.PSP_UNKNOWN).outcome()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theEndsHaveToFitTheType() {
        for (PaymentType type : PaymentType.values()) {
            assertThatThrownBy(() -> terms(type, null, null))
                    .as("%s from nowhere to nowhere", type)
                    .isInstanceOf(InvalidPayment.class);
        }
        assertThatThrownBy(() -> terms(PaymentType.TOP_UP, ALICE, CHAI)).isInstanceOf(InvalidPayment.class);
        assertThatThrownBy(() -> terms(PaymentType.P2P, ALICE, null)).isInstanceOf(InvalidPayment.class);
        assertThatThrownBy(() -> terms(PaymentType.P2P, ALICE, ALICE)).isInstanceOf(InvalidPayment.class);
        assertThatThrownBy(() -> terms(PaymentType.PAYOUT, ALICE, CHAI)).isInstanceOf(InvalidPayment.class);
        assertThatThrownBy(() -> terms(PaymentType.REFUND, CHAI, ALICE))
                .as("a refund needs the payment it gives back")
                .isInstanceOf(InvalidPayment.class);
    }

    /** A payment that got to this state in an ordinary way, with funds held where that applies. */
    private static Payment in(PaymentState state) {
        Payment initiated = Payment.initiated(terms(PaymentType.PAYMENT, ALICE, CHAI));
        Payment held = initiated.checksPassed().fundsHeld(UUID.randomUUID(), NOW);
        Payment submitted = held.submitted(NOW.plusSeconds(300), NOW);
        return switch (state) {
            case INITIATED -> initiated;
            case FUNDS_HELD -> held;
            case PENDING_PSP -> held.queued("breaker open", NOW);
            case PSP_SUBMITTED -> submitted;
            case PSP_UNKNOWN -> submitted.unknown("timeout", NOW);
            case PSP_CONFIRMED -> submitted.answered(YES, "test", NOW);
            case POSTED -> submitted.answered(YES, "test", NOW).posted(UUID.randomUUID(), NOW);
            case COMPLETED ->
                submitted
                        .answered(YES, "test", NOW)
                        .posted(UUID.randomUUID(), NOW)
                        .completed(NOW);
            case COMPENSATING -> submitted.answered(NO, "test", NOW);
            case COMPENSATED -> submitted.answered(NO, "test", NOW).compensated(NOW);
            case FAILED -> initiated.failed("RISK_DECLINED", "test", NOW);
        };
    }

    private static PaymentTerms terms(PaymentType type, UUID payer, UUID payee) {
        return PaymentTerms.of(
                new PaymentId(UUID.randomUUID()),
                new TenantId(UUID.randomUUID()),
                type,
                payer,
                payee,
                AMOUNT,
                "order_1",
                200,
                NOW);
    }
}
