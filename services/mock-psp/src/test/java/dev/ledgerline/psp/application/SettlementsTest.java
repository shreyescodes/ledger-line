package dev.ledgerline.psp.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.psp.domain.Behaviour;
import dev.ledgerline.psp.domain.Behaviour.Outcome;
import dev.ledgerline.psp.domain.Discrepancy;
import dev.ledgerline.psp.domain.Discrepancy.Reason;
import dev.ledgerline.psp.domain.LineType;
import dev.ledgerline.psp.domain.PaymentKind;
import dev.ledgerline.psp.domain.PaymentOrder;
import dev.ledgerline.psp.domain.SettlementFile;
import dev.ledgerline.psp.domain.SettlementLine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SettlementsTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");
    private static final UUID ACME = UUID.randomUUID();

    private final Time time = new Time(Instant.parse("2026-11-02T14:00:00Z"));
    private final PspSimulator psp =
            new PspSimulator((_, _) -> {}, (_, _) -> {}, UUID::randomUUID, time, new Random(1), 15_000);
    private final Settlements settlements = new Settlements(psp, UUID::randomUUID, time);

    @Test
    void settlesWhatWasExecutedThatDayInOrder() throws Exception {
        UUID payIn = pay(ACME, PaymentKind.PAY_IN, 100);
        UUID onUs = pay(ACME, PaymentKind.ON_US, 200);
        UUID payOut = pay(ACME, PaymentKind.PAY_OUT, 50);
        pay(UUID.randomUUID(), PaymentKind.PAY_IN, 999);
        psp.behave(declining());
        pay(ACME, PaymentKind.PAY_IN, 777);
        time.now = Instant.parse("2026-11-03T00:00:00Z");

        SettlementFile file = settlements.file(ACME, DAY).orElseThrow();

        assertThat(file.lines())
                .as("not the declined payment and not another account's")
                .extracting(SettlementLine::paymentId)
                .containsExactly(payIn, onUs, payOut);
        assertThat(file.lines())
                .extracting(SettlementLine::type)
                .containsExactly(LineType.PAY_IN, LineType.ON_US, LineType.PAY_OUT);
        assertThat(settlements.file(ACME, DAY)).as("the same file again").contains(file);
    }

    @Test
    void aFileIsOnlyThereOnceTheDayIsOver() throws Exception {
        pay(ACME, PaymentKind.PAY_IN, 100);
        time.now = Instant.parse("2026-11-02T23:59:59.999Z");
        assertThat(settlements.file(ACME, DAY)).isEmpty();
        assertThat(settlements.accounts(DAY)).isEmpty();

        time.now = Instant.parse("2026-11-03T00:00:00Z");

        assertThat(settlements.accounts(DAY)).containsExactly(ACME);
        assertThat(settlements.file(ACME, DAY)).isPresent();
        assertThat(settlements.file(UUID.randomUUID(), DAY))
                .as("an account that never paid")
                .isEmpty();
    }

    @Test
    void theDayOfAPaymentIsWhenItWasExecuted() throws Exception {
        time.now = Instant.parse("2026-11-02T23:59:59.999Z");
        UUID before = pay(ACME, PaymentKind.PAY_IN, 100);
        time.now = Instant.parse("2026-11-03T00:00:00Z");
        UUID after = pay(ACME, PaymentKind.PAY_IN, 100);
        time.now = Instant.parse("2026-11-05T00:00:00Z");

        // The later day is asked for first, and still doesn't get the earlier one's payment.
        assertThat(payments(DAY.plusDays(1))).containsExactly(after);
        assertThat(payments(DAY)).containsExactly(before);
        assertThat(payments(DAY.plusDays(2))).as("a day without payments").isEmpty();
    }

    @Test
    void aChargebackIsSettledOnItsOwnDayWithItsFee() throws Exception {
        UUID payment = pay(ACME, PaymentKind.PAY_IN, 100_000);
        time.now = Instant.parse("2026-11-03T09:00:00Z");
        UUID chargeback = psp.chargeBack(payment).id();
        time.now = Instant.parse("2026-11-04T00:00:00Z");

        assertThat(settlements.file(ACME, DAY.plusDays(1)).orElseThrow().lines())
                .containsExactly(
                        new SettlementLine(
                                chargeback.toString(), payment, LineType.CHARGEBACK, Money.of(100_000, "INR")),
                        new SettlementLine(
                                chargeback.toString(), payment, LineType.DISPUTE_FEE, Money.of(15_000, "INR")));
    }

    @Test
    void plantsEachMistakeOnALineOfItsOwn() throws Exception {
        UUID amount = pay(ACME, PaymentKind.PAY_IN, 100);
        UUID currency = pay(ACME, PaymentKind.PAY_IN, 200);
        UUID missing = pay(ACME, PaymentKind.PAY_IN, 300);
        UUID late = pay(ACME, PaymentKind.PAY_IN, 400);
        UUID twice = pay(ACME, PaymentKind.PAY_IN, 500);
        UUID right = pay(ACME, PaymentKind.PAY_IN, 600);

        Settlements.Closed closed = settlements.close(
                ACME,
                DAY,
                List.of(
                        plant(Reason.AMOUNT_MISMATCH),
                        plant(Reason.CURRENCY_MISMATCH),
                        plant(Reason.MISSING_IN_PSP),
                        plant(Reason.TIMING_DIFF),
                        plant(Reason.DUPLICATE_IN_PSP),
                        plant(Reason.MISSING_IN_LEDGER)));

        assertThat(closed.planted())
                .extracting(planted -> planted.line().paymentId())
                .containsExactly(amount, currency, missing, late, twice, null);
        List<SettlementLine> lines = closed.file().lines();
        assertThat(lines)
                .extracting(SettlementLine::paymentId)
                .containsExactly(amount, currency, twice, right, twice, null);
        assertThat(lines)
                .extracting(SettlementLine::amount)
                .containsExactly(
                        Money.of(200, "INR"),
                        Money.of(200, "USD"),
                        Money.of(500, "INR"),
                        Money.of(600, "INR"),
                        Money.of(500, "INR"),
                        Money.of(30_000, "INR"));

        time.now = Instant.parse("2026-11-05T00:00:00Z");
        assertThat(payments(DAY.plusDays(1)))
                .as("the late line comes the next day, the missing one never")
                .containsExactly(late);
        assertThat(payments(DAY.plusDays(2))).isEmpty();
    }

    @Test
    void plantsAMistakeWhereItIsToldTo() throws Exception {
        pay(ACME, PaymentKind.PAY_IN, 100);
        UUID onUs = pay(ACME, PaymentKind.ON_US, 200);
        UUID payOut = pay(ACME, PaymentKind.PAY_OUT, 300);

        settlements.close(
                ACME,
                DAY,
                List.of(
                        new Discrepancy(Reason.AMOUNT_MISMATCH, payOut, null, 299L, null),
                        new Discrepancy(Reason.CURRENCY_MISMATCH, null, LineType.ON_US, null, CurrencyCode.of("JPY"))));

        assertThat(settlements.file(ACME, DAY).orElseThrow().lines())
                .extracting(SettlementLine::amount)
                .containsExactly(Money.of(100, "INR"), Money.of(200, "JPY"), Money.of(299, "INR"));
        assertThat(onUs).isNotNull();
    }

    @Test
    void refusesMistakesThatAreNone() throws Exception {
        UUID payment = pay(ACME, PaymentKind.PAY_IN, 100);

        assertRefused(new Discrepancy(Reason.AMOUNT_MISMATCH, payment, null, 100L, null));
        assertRefused(new Discrepancy(Reason.MISSING_IN_PSP, UUID.randomUUID(), null, null, null));
        assertRefused(new Discrepancy(Reason.MISSING_IN_PSP, null, LineType.CHARGEBACK, null, null));

        settlements.close(ACME, DAY, List.of());
        assertThatThrownBy(() -> settlements.close(ACME, DAY, List.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aPaymentAfterAnEarlyFileIsNotForgotten() throws Exception {
        pay(ACME, PaymentKind.PAY_IN, 100);
        settlements.close(ACME, DAY, List.of());
        UUID later = pay(ACME, PaymentKind.PAY_IN, 200);
        time.now = Instant.parse("2026-11-04T00:00:00Z");

        assertThat(payments(DAY.plusDays(1))).containsExactly(later);
    }

    private void assertRefused(Discrepancy discrepancy) {
        assertThatThrownBy(() -> settlements.close(ACME, DAY, List.of(discrepancy)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private List<UUID> payments(LocalDate date) {
        return settlements.file(ACME, date).orElseThrow().lines().stream()
                .map(SettlementLine::paymentId)
                .toList();
    }

    private static Discrepancy plant(Reason reason) {
        return new Discrepancy(reason, null, null, null, null);
    }

    private UUID pay(UUID account, PaymentKind kind, long amount) throws InterruptedException {
        UUID id = UUID.randomUUID();
        psp.submit(new PaymentOrder(account, id, kind, Money.of(amount, "INR"), time.now.plusSeconds(60)));
        time.now = time.now.plusNanos(1_000);
        return id;
    }

    private static Behaviour declining() {
        return new Behaviour(
                Outcome.DECLINE,
                Duration.ZERO,
                Duration.ZERO,
                Behaviour.Fault.NONE,
                100,
                null,
                Behaviour.Fault.NONE,
                Behaviour.Webhooks.DELIVERED,
                Duration.ZERO);
    }

    private static final class Time extends Clock {

        private Instant now;

        Time(Instant now) {
            this.now = now;
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException("everything is in UTC");
        }
    }
}
