package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.FakeLedger.Leg.credit;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.reconciliation.Company.Line;
import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.BreakStore.Filter;
import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.Payments.Status;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.application.ReportStore.Total;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.Resolution;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The story of DOMAIN.md §11, from Alice's top-up (E1) to the day after (E7), with its numbers. */
@ReconciliationIntegrationTest
class WorkedExampleIntegrationTest {

    private static final LocalDate DAY_1 = LocalDate.parse("2026-11-02");

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePayments payments;

    @Autowired
    private FakePsp psp;

    @Autowired
    private ReconciliationService reconciliation;

    @Autowired
    private DayStore days;

    @Autowired
    private ReportStore reports;

    @Autowired
    private BreakService breaks;

    @Test
    void dayOneOfAcme() {
        Company acme = new Company(ledger, payments, psp);
        UUID clearing = acme.own("PSP_CLEARING");
        UUID fees = acme.own("FEE_REVENUE");
        Line e1 = acme.topUp(DAY_1, acme.alice, 100_000);
        Line e2 = acme.transfer(DAY_1, 25_000);
        Line e3a = acme.pay(
                DAY_1,
                "PAYMENT",
                "ON_US",
                40_000,
                debit(acme.alice, 40_000),
                credit(acme.chai, 39_200),
                credit(fees, 800));
        Line e3b = acme.pay(
                DAY_1,
                "PAYMENT",
                "PAY_IN",
                99_999,
                debit(clearing, 99_999),
                credit(acme.chai, 97_999),
                credit(fees, 2_000));
        Line e4 = acme.pay(DAY_1, "REFUND", "ON_US", 40_000, debit(acme.chai, 40_000), credit(acme.alice, 40_000));
        UUID chargeback = UUID.randomUUID();
        Line e5a = acme.chargeback(DAY_1, e3b, "CHARGEBACK", chargeback);
        Line e5b = acme.chargeback(DAY_1, e3b, "DISPUTE_FEE", chargeback);
        Line e6 = acme.unknown(
                DAY_1,
                "PAYMENT",
                "ON_US",
                30_000,
                debit(acme.alice, 30_000),
                credit(acme.chai, 29_400),
                credit(fees, 600));
        Line erin = Company.unannounced(30_000);
        acme.deliver(DAY_1, e1, e2, e3a, e3b, e4, e5a, e5b, e6, erin);

        assertThat(reconciliation.reconcile(acme.tenant, DAY_1)).isTrue();

        // E7.1: the PSP pays the net into the bank.
        assertThat(acme.balance(acme.own("SETTLEMENT_BANK"))).isEqualTo(115_000);
        // E7.2: the file is the answer that Alice's payment to Chai Co was waiting for.
        assertThat(payments.status(e6.paymentId())).isEqualTo(Status.COMPLETED);
        assertThat(acme.balance(acme.alice)).isEqualTo(45_000);
        assertThat(acme.balance(acme.chai)).isEqualTo(11_600);
        assertThat(acme.balance(fees)).isEqualTo(3_400);
        // E7.3: the one amount nobody can explain is parked, and clearing is back to zero (I18).
        assertThat(acme.balance(clearing)).isZero();
        assertThat(acme.balance(acme.own("SUSPENSE"))).isEqualTo(30_000);

        assertThat(days.find(acme.tenant, DAY_1).orElseThrow()).satisfies(day -> {
            assertThat(day.state()).isEqualTo(DayStore.State.COMPLETED);
            assertThat(day.file().lines()).isEqualTo(9);
            assertThat(day.unresolvedPayments()).isZero();
        });
        assertThat(reports.result(acme.tenant, DAY_1)).satisfies(result -> {
            assertThat(result.matched()).isEqualTo(8);
            assertThat(result.breaks()).isEqualTo(Map.of(Reason.MISSING_IN_LEDGER, 1));
            assertThat(result.openBreaks()).isEqualTo(1);
            assertThat(result.totals())
                    .singleElement()
                    .satisfies(total -> assertThat(withoutTransaction(total))
                            .isEqualTo(new Total(CurrencyCode.of("INR"), 0, 85_000, 115_000, -30_000, 0, null)));
        });

        // E7.4: ops trace it to Erin's transfer to Bob.
        SettlementBreak found =
                breaks.list(acme.tenant, new Filter(null, null, null, null, 10)).getFirst();
        SettlementBreak resolved = breaks.resolve(
                acme.tenant,
                found.id(),
                new Resolution.Move(List.of(
                        new Resolution.Move.Destination(CurrencyCode.of("INR"), new AccountRef.ById(acme.bob)))),
                "asha",
                "Erin sent this to Bob, ticket 4711");

        assertThat(resolved.state()).isEqualTo(SettlementBreak.State.RESOLVED);
        assertThat(acme.balance(acme.own("SUSPENSE"))).isZero();
        assertThat(acme.balance(acme.bob)).isEqualTo(55_000);
        assertThat(breaks.history(resolved))
                .extracting(BreakEvent::actor, BreakEvent::kind)
                .containsExactly(
                        tuple("reconciliation", BreakEvent.Kind.OPENED),
                        tuple("asha", BreakEvent.Kind.RESOLUTION_REQUESTED),
                        tuple("asha", BreakEvent.Kind.RESOLVED));
    }

    private static Total withoutTransaction(Total total) {
        return new Total(
                total.currency(),
                total.opening(),
                total.booked(),
                total.settled(),
                total.parked(),
                total.closing(),
                null);
    }
}
