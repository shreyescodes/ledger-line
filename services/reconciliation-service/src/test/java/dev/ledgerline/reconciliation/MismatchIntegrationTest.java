package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.Company.unannounced;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.credit;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.groups.Tuple.tuple;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.Company.Line;
import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.BreakStore.Filter;
import dev.ledgerline.reconciliation.application.Payments.Status;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.application.ReportStore.Total;
import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.BreakEvent.Kind;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.SettlementBreak.State;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Every way in which the two sides can differ, and what the books look like afterwards. */
@ReconciliationIntegrationTest
class MismatchIntegrationTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePayments payments;

    @Autowired
    private FakePsp psp;

    @Autowired
    private ReconciliationService reconciliation;

    @Autowired
    private ReportStore reports;

    @Autowired
    private BreakService breaks;

    private Company acme;

    @BeforeEach
    void open() {
        acme = new Company(ledger, payments, psp);
    }

    @Test
    void aDayWithoutMistakesHasNoBreaks() {
        acme.deliver(
                DAY,
                acme.topUp(DAY, acme.alice, 1_000),
                acme.topUp(DAY, acme.alice, 2_000),
                acme.transfer(DAY, 500),
                acme.payout(DAY, 700),
                acme.topUp(DAY, acme.bob, 3_000));

        reconcile(DAY);

        assertThat(all()).isEmpty();
        assertThat(reports.result(acme.tenant, DAY).matched()).isEqualTo(5);
        assertClearing(0);
        assertSuspense(0);
        assertThat(acme.balance(acme.own("SETTLEMENT_BANK"))).isEqualTo(5_300);
    }

    @Test
    void anEmptyDayPostsNothing() {
        acme.deliver(DAY);

        reconcile(DAY);

        assertThat(ledger.transactions(acme.tenant)).isEmpty();
        assertThat(reports.result(acme.tenant, DAY).totals()).isEmpty();
    }

    @Test
    void anotherAmount() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, topUp.withAmount(1_100));

        reconcile(DAY);

        SettlementBreak found = only(Reason.AMOUNT_MISMATCH, State.OPEN);
        assertThat(found.parked()).containsExactly(rupees(-100));
        assertThat(found.explanation()).isEqualTo("the PSP settled INR 11.00, the books have INR 10.00");
        assertThat(acme.balance(acme.own("SETTLEMENT_BANK"))).isEqualTo(1_100);
        assertClearing(0);
        assertSuspense(100);
    }

    @Test
    void anotherCurrency() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, topUp.withCurrency("USD"));

        reconcile(DAY);

        SettlementBreak found = only(Reason.CURRENCY_MISMATCH, State.OPEN);
        assertThat(found.parked()).containsExactly(rupees(1_000), Money.of(-1_000, "USD"));
        assertClearing(0);
        assertThat(acme.balance(acme.own("PSP_CLEARING", "USD"))).isZero();
        assertSuspense(-1_000);
        assertThat(-ledger.balance(acme.own("SUSPENSE", "USD"))).isEqualTo(1_000);
        assertThat(ledger.balance(acme.own("SETTLEMENT_BANK", "USD"))).isEqualTo(1_000);
    }

    @Test
    void theSameLineTwice() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, topUp, topUp);

        reconcile(DAY);

        SettlementBreak found = only(Reason.DUPLICATE_IN_PSP, State.OPEN);
        assertThat(found.line().number()).isEqualTo(2);
        assertThat(found.parked()).containsExactly(rupees(-1_000));
        assertThat(reports.result(acme.tenant, DAY).matched()).isEqualTo(1);
        assertClearing(0);
        assertSuspense(1_000);
    }

    @Test
    void theSameLineAgainTheNextDay() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, topUp);
        acme.deliver(DAY.plusDays(1), topUp.withAmount(1_500));

        reconcile(DAY);
        reconcile(DAY.plusDays(1));

        SettlementBreak found = only(Reason.DUPLICATE_IN_PSP, State.OPEN);
        assertThat(found.day()).isEqualTo(DAY.plusDays(1));
        assertThat(found.parked()).containsExactly(rupees(-1_500));
        assertThat(payments.told(topUp.paymentId()))
                .as("the payment has nothing to do with the second line")
                .isEmpty();
        assertClearing(0);
    }

    @Test
    void aLineNobodyKnows() {
        acme.deliver(DAY, unannounced(1_000));

        reconcile(DAY);

        SettlementBreak found = only(Reason.MISSING_IN_LEDGER, State.OPEN);
        assertThat(found.explanation()).contains("no payment of ours has the PSP's reference PSP-");
        assertThat(found.parked()).containsExactly(rupees(-1_000));
        assertClearing(0);
        assertSuspense(1_000);
    }

    @Test
    void aLineForAPaymentThatFailed() {
        acme.deliver(DAY, acme.inState(DAY, Status.FAILED, 1_000));

        reconcile(DAY);

        assertThat(only(Reason.MISSING_IN_LEDGER, State.OPEN).explanation()).contains("is FAILED in payment-service");
        assertClearing(0);
    }

    @Test
    void aLineThatOnlyLostOurPaymentId() {
        acme.deliver(DAY, acme.topUp(DAY, acme.alice, 1_000).withoutPaymentId());

        reconcile(DAY);

        assertThat(all()).isEmpty();
        assertClearing(0);
    }

    @Test
    void aLineThatComesOneDayLate() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY);
        acme.deliver(DAY.plusDays(1), topUp);

        reconcile(DAY);

        SettlementBreak late = only(Reason.TIMING_DIFF, State.OPEN);
        assertThat(late.parked()).isEmpty();
        assertClearing(1_000);
        assertThat(total(DAY)).isEqualTo(new Sums(0, 1_000, 0, 0, 1_000));

        reconcile(DAY.plusDays(1));

        SettlementBreak resolved = only(Reason.TIMING_DIFF, State.RESOLVED);
        assertThat(resolved.id()).isEqualTo(late.id());
        assertThat(resolved.decision().by()).isEqualTo("reconciliation");
        assertThat(resolved.decision().note()).contains("line 1 of 2026-11-03");
        assertThat(total(DAY.plusDays(1))).isEqualTo(new Sums(1_000, 0, 1_000, 0, 0));
        assertClearing(0);
        assertSuspense(0);
    }

    @Test
    void aLateLineWithAnotherAmount() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY);
        acme.deliver(DAY.plusDays(1), topUp.withAmount(900));

        reconcile(DAY);
        reconcile(DAY.plusDays(1));

        SettlementBreak found = only(Reason.AMOUNT_MISMATCH, State.OPEN);
        assertThat(found.day()).as("the day it was found on stays").isEqualTo(DAY);
        assertThat(found.parked()).containsExactly(rupees(100));
        assertThat(breaks.history(found)).extracting(BreakEvent::kind).containsExactly(Kind.OPENED, Kind.RECLASSIFIED);
        assertClearing(0);
        assertSuspense(-100);
    }

    @Test
    void aLineThatNeverComes() {
        acme.topUp(DAY, acme.alice, 1_000);
        deliverNothing(DAY, 3);

        reconcile(DAY);
        reconcile(DAY.plusDays(1));

        assertThat(only(Reason.TIMING_DIFF, State.OPEN).parked()).isEmpty();
        assertClearing(1_000);

        reconcile(DAY.plusDays(2));

        SettlementBreak found = only(Reason.MISSING_IN_PSP, State.OPEN);
        assertThat(found.parked()).containsExactly(rupees(1_000));
        assertThat(breaks.history(found))
                .extracting(BreakEvent::kind, BreakEvent::reason)
                .containsExactly(
                        tuple(Kind.OPENED, Reason.TIMING_DIFF), tuple(Kind.RECLASSIFIED, Reason.MISSING_IN_PSP));
        assertThat(total(DAY.plusDays(2))).isEqualTo(new Sums(1_000, 0, 0, 1_000, 0));
        assertClearing(0);
        assertSuspense(-1_000);
    }

    /** By then the money is in suspense, and only a person may say that the two belong together. */
    @Test
    void aLineThatComesAfterItWasGivenUp() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        deliverNothing(DAY, 3);
        acme.deliver(DAY.plusDays(3), topUp);

        for (int day = 0; day <= 3; day++) {
            reconcile(DAY.plusDays(day));
        }

        List<SettlementBreak> found = all();
        assertThat(found)
                .extracting(SettlementBreak::reason)
                .containsExactly(Reason.MISSING_IN_PSP, Reason.MISSING_IN_LEDGER);
        assertThat(found.getLast().related()).isEqualTo(found.getFirst().id());
        assertClearing(0);
        assertSuspense(0);
    }

    /** The PSP was told before midnight, the ledger after it. */
    @Test
    void aPaymentAcrossMidnight() {
        Line topUp = acme.topUp(DAY.plusDays(1), acme.alice, 1_000);
        acme.deliver(DAY, topUp);
        acme.deliver(DAY.plusDays(1));

        reconcile(DAY);

        assertThat(all())
                .as("payment-service knows where it is, so nothing has to wait")
                .isEmpty();
        assertClearing(0);

        reconcile(DAY.plusDays(1));

        assertThat(all()).isEmpty();
        assertThat(total(DAY.plusDays(1))).isEqualTo(new Sums(0, 0, 0, 0, 0));
    }

    @Test
    void aPaymentThatIsStillBeingBooked() {
        Line slow = acme.inState(DAY, Status.IN_PROGRESS, 1_000);
        acme.deliver(DAY, slow);
        deliverNothing(DAY.plusDays(1), 2);

        reconcile(DAY);

        assertThat(only(Reason.TIMING_DIFF, State.OPEN).explanation()).contains("is still being booked");
        assertClearing(-1_000);

        reconcile(DAY.plusDays(1));
        reconcile(DAY.plusDays(2));

        assertThat(only(Reason.MISSING_IN_LEDGER, State.OPEN).parked()).containsExactly(rupees(-1_000));
        assertClearing(0);
        assertSuspense(1_000);
    }

    @Test
    void aChargebackThatWasntBookedYet() {
        Line payment = acme.pay(
                DAY, "PAYMENT", "PAY_IN", 1_000, debit(acme.own("PSP_CLEARING"), 1_000), credit(acme.chai, 1_000));
        UUID id = UUID.randomUUID();
        acme.deliver(DAY, payment, new Line(id.toString(), payment.paymentId(), "CHARGEBACK", 1_000, "INR"));
        acme.deliver(DAY.plusDays(1));

        reconcile(DAY);
        assertThat(only(Reason.TIMING_DIFF, State.OPEN).explanation()).contains("hasn't booked chargeback");

        acme.chargeback(DAY.plusDays(1), payment, "CHARGEBACK", id);
        reconcile(DAY.plusDays(1));

        only(Reason.TIMING_DIFF, State.RESOLVED);
        assertClearing(0);
        assertSuspense(0);
    }

    @Test
    void aChargebackOfAPaymentWeDontHave() {
        acme.deliver(DAY, new Line(UUID.randomUUID().toString(), UUID.randomUUID(), "CHARGEBACK", 1_000, "INR"));

        reconcile(DAY);

        assertThat(only(Reason.MISSING_IN_LEDGER, State.OPEN).parked()).containsExactly(rupees(1_000));
        assertClearing(0);
    }

    /** No money went through the PSP, so nothing is parked. The books are still wrong. */
    @Test
    void differencesOnUsParkNothing() {
        acme.topUp(DAY.minusDays(1), acme.alice, 10_000);
        Line transfer = acme.transfer(DAY, 1_000);
        acme.deliver(DAY, transfer.withAmount(999));

        reconcile(DAY);

        assertThat(only(Reason.AMOUNT_MISMATCH, State.OPEN).parked()).isEmpty();
        assertSuspense(0);
    }

    /** Somebody can move money between accounts in the ledger without the PSP. */
    @Test
    void aTransferThatIsntAPaymentIsNoneOfThePspsBusiness() {
        acme.topUp(DAY.minusDays(1), acme.alice, 10_000);
        ledger.record(acme.tenant, "TRANSFER", "bonus-7", Company.noon(DAY), debit(acme.alice, 5), credit(acme.bob, 5));
        ledger.record(
                acme.tenant,
                "TRANSFER",
                UUID.randomUUID().toString(),
                Company.noon(DAY),
                debit(acme.alice, 5),
                credit(acme.bob, 5));
        acme.deliver(DAY);

        reconcile(DAY);

        assertThat(all()).isEmpty();
    }

    @Test
    void aTransferThatIsAPaymentHasToBeInTheFile() {
        acme.topUp(DAY.minusDays(1), acme.alice, 10_000);
        acme.transfer(DAY, 1_000);
        acme.deliver(DAY);

        reconcile(DAY);

        only(Reason.TIMING_DIFF, State.OPEN);
    }

    @Test
    void whoeverMovesClearingByHandHasToExplainIt() {
        ledger.record(
                acme.tenant,
                "ADJUSTMENT",
                "typo",
                Company.noon(DAY),
                debit(acme.own("PSP_CLEARING"), 1_000),
                credit(acme.own("WRITE_OFF"), 1_000));
        acme.deliver(DAY);

        reconcile(DAY);

        assertThat(only(Reason.MISSING_IN_PSP, State.OPEN).explanation()).contains("without a payment behind it");
        assertClearing(0);
    }

    @Test
    void allAtOnce() {
        Line late = acme.topUp(DAY, acme.alice, 1);
        Line amount = acme.topUp(DAY, acme.alice, 10);
        Line currency = acme.topUp(DAY, acme.alice, 100);
        Line twice = acme.topUp(DAY, acme.alice, 1_000);
        acme.topUp(DAY, acme.alice, 10_000);
        Line good = acme.payout(DAY, 100_000);
        acme.deliver(
                DAY, twice, amount.withAmount(20), good, currency.withCurrency("USD"), unannounced(1_000_000), twice);
        acme.deliver(DAY.plusDays(1), late);
        acme.deliver(DAY.plusDays(2));

        reconcile(DAY);
        assertThat(reports.result(acme.tenant, DAY).breaks())
                .containsOnly(
                        entry(Reason.TIMING_DIFF, 2),
                        entry(Reason.AMOUNT_MISMATCH, 1),
                        entry(Reason.CURRENCY_MISMATCH, 1),
                        entry(Reason.DUPLICATE_IN_PSP, 1),
                        entry(Reason.MISSING_IN_LEDGER, 1));
        reconcile(DAY.plusDays(1));
        reconcile(DAY.plusDays(2));

        assertThat(all())
                .extracting(SettlementBreak::reason, SettlementBreak::state)
                .containsExactlyInAnyOrder(
                        tuple(Reason.TIMING_DIFF, State.RESOLVED),
                        tuple(Reason.AMOUNT_MISMATCH, State.OPEN),
                        tuple(Reason.CURRENCY_MISMATCH, State.OPEN),
                        tuple(Reason.DUPLICATE_IN_PSP, State.OPEN),
                        tuple(Reason.MISSING_IN_PSP, State.OPEN),
                        tuple(Reason.MISSING_IN_LEDGER, State.OPEN));
        assertClearing(0);
        assertThat(ledger.balance(acme.own("PSP_CLEARING", "USD"))).isZero();
        // 10 too much, 1000 twice, 1000000 unknown; 100 in the wrong currency and 10000 never paid.
        assertSuspense(10 + 1_000 + 1_000_000 - 100 - 10_000);
    }

    private record Sums(long opening, long booked, long settled, long parked, long closing) {}

    private Sums total(LocalDate day) {
        Total total = reports.result(acme.tenant, day).totals().getFirst();
        return new Sums(total.opening(), total.booked(), total.settled(), total.parked(), total.closing());
    }

    private void deliverNothing(LocalDate from, int howManyDays) {
        from.datesUntil(from.plusDays(howManyDays)).forEach(acme::deliver);
    }

    private void reconcile(LocalDate day) {
        assertThat(reconciliation.reconcile(acme.tenant, day)).isTrue();
    }

    private List<SettlementBreak> all() {
        return breaks.list(acme.tenant, new Filter(null, null, null, null, 100));
    }

    private SettlementBreak only(Reason reason, State state) {
        List<SettlementBreak> found = all();
        assertThat(found).hasSize(1);
        assertThat(found.getFirst().reason()).isEqualTo(reason);
        assertThat(found.getFirst().state()).isEqualTo(state);
        return found.getFirst();
    }

    private void assertClearing(long expected) {
        assertThat(acme.balance(acme.own("PSP_CLEARING"))).as("clearing").isEqualTo(expected);
    }

    /** Positive: we got money that isn't ours yet. */
    private void assertSuspense(long expected) {
        assertThat(acme.balance(acme.own("SUSPENSE"))).as("suspense").isEqualTo(expected);
    }

    private static Money rupees(long amount) {
        return Money.of(amount, "INR");
    }
}
