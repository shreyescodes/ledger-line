package dev.ledgerline.reconciliation.domain;

import static dev.ledgerline.reconciliation.domain.Samples.DAY;
import static dev.ledgerline.reconciliation.domain.Samples.book;
import static dev.ledgerline.reconciliation.domain.Samples.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.Finding.Broken;
import dev.ledgerline.reconciliation.domain.Posting.Entry;
import dev.ledgerline.reconciliation.domain.ReconciliationException.InvalidResolution;
import dev.ledgerline.reconciliation.domain.ReconciliationException.NotOpen;
import dev.ledgerline.reconciliation.domain.Resolution.Accept;
import dev.ledgerline.reconciliation.domain.Resolution.Correct;
import dev.ledgerline.reconciliation.domain.Resolution.Move;
import dev.ledgerline.reconciliation.domain.Resolution.Move.Destination;
import dev.ledgerline.reconciliation.domain.Resolution.Offset;
import dev.ledgerline.reconciliation.domain.SettlementBreak.Decision;
import dev.ledgerline.reconciliation.domain.SettlementBreak.State;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SettlementBreakTest {

    private static final AccountRef CLEARING = new AccountRef.Own(SystemAccount.PSP_CLEARING);
    private static final AccountRef SUSPENSE = new AccountRef.Own(SystemAccount.SUSPENSE);
    private static final AccountRef WRITE_OFF = new AccountRef.Own(SystemAccount.WRITE_OFF);
    private static final AccountRef BOB = new AccountRef.ById(UUID.randomUUID());
    private static final CurrencyCode INR = CurrencyCode.of("INR");
    private static final CurrencyCode USD = CurrencyCode.of("USD");
    private static final Money RUPEES = Money.of(30_000, "INR");

    private final UUID posting = UUID.randomUUID();

    /** E7.3 and E7.4 of DOMAIN.md: Erin's transfer to Bob, which our books don't have. */
    @Test
    void aPayInNobodyKnowsIsParkedAndThenGivenToBob() {
        SettlementBreak found = missingInLedger(RUPEES);

        assertThat(found.parking(posting, DAY).orElseThrow()).satisfies(parking -> {
            assertThat(parking.reference()).isEqualTo("park-" + found.id());
            assertThat(parking.purpose().ledgerType()).isEqualTo("ADJUSTMENT");
            assertThat(parking.entries())
                    .containsExactly(new Entry(CLEARING, Side.DEBIT, RUPEES), new Entry(SUSPENSE, Side.CREDIT, RUPEES));
        });
        assertThat(found.resolution(posting, move(INR, BOB)).orElseThrow()).satisfies(resolution -> {
            assertThat(resolution.reference()).isEqualTo("resolve-" + posting);
            assertThat(resolution.entries())
                    .containsExactly(new Entry(SUSPENSE, Side.DEBIT, RUPEES), new Entry(BOB, Side.CREDIT, RUPEES));
        });
    }

    @Test
    void whatThePspNeverPaidCanBeWrittenOff() {
        SettlementBreak found = open(new Broken(
                Reason.MISSING_IN_PSP, null, book(DAY, ItemType.PAY_IN, UUID.randomUUID(), RUPEES), "missing", null));

        assertThat(found.parking(posting, DAY).orElseThrow().entries())
                .containsExactly(new Entry(SUSPENSE, Side.DEBIT, RUPEES), new Entry(CLEARING, Side.CREDIT, RUPEES));
        assertThat(found.resolution(posting, move(INR, WRITE_OFF)).orElseThrow().entries())
                .containsExactly(new Entry(WRITE_OFF, Side.DEBIT, RUPEES), new Entry(SUSPENSE, Side.CREDIT, RUPEES));
    }

    @Test
    void everyCurrencyNeedsADestination() {
        UUID payment = UUID.randomUUID();
        SettlementBreak found = open(new Broken(
                Reason.CURRENCY_MISMATCH,
                line(DAY, 1, ItemType.PAY_IN, payment, Money.of(30_000, "USD")),
                book(DAY, ItemType.PAY_IN, payment, RUPEES),
                "other currency",
                null));

        assertThatThrownBy(() -> found.resolution(posting, move(INR, BOB))).isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> found.resolution(
                        posting, new Move(List.of(new Destination(INR, BOB), new Destination(INR, WRITE_OFF)))))
                .isInstanceOf(InvalidResolution.class);
        assertThat(found.resolution(
                                posting, new Move(List.of(new Destination(USD, BOB), new Destination(INR, WRITE_OFF))))
                        .orElseThrow()
                        .entries())
                .hasSize(4);
    }

    @Test
    void parkedMoneyHasToGoSomewhere() {
        SettlementBreak found = missingInLedger(RUPEES);

        assertThatThrownBy(() -> found.resolution(posting, new Accept())).isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> found.resolution(posting, new Correct(UUID.randomUUID(), UUID.randomUUID(), RUPEES)))
                .isInstanceOf(InvalidResolution.class);
    }

    @Test
    void aBreakOnUsHasNothingParkedAndCanBeCorrected() {
        SettlementBreak found = open(new Broken(
                Reason.MISSING_IN_LEDGER,
                line(DAY, 1, ItemType.ON_US, UUID.randomUUID(), RUPEES),
                null,
                "unknown",
                null));
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        assertThat(found.parking(posting, DAY)).isEmpty();
        assertThat(found.resolution(posting, new Accept())).isEmpty();
        assertThat(found.resolution(posting, new Correct(alice, bob, RUPEES))
                        .orElseThrow()
                        .entries())
                .containsExactly(
                        new Entry(new AccountRef.ById(alice), Side.DEBIT, RUPEES),
                        new Entry(new AccountRef.ById(bob), Side.CREDIT, RUPEES));
        assertThatThrownBy(() -> found.resolution(posting, move(INR, BOB))).isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> found.resolution(posting, new Correct(alice, alice, RUPEES)))
                .isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> found.resolution(posting, new Correct(alice, bob, RUPEES.negate())))
                .isInstanceOf(InvalidResolution.class);
    }

    @Test
    void whatIsOnlyLateCannotBeResolvedByHand() {
        SettlementBreak late = open(new Broken(
                Reason.TIMING_DIFF, null, book(DAY, ItemType.PAY_IN, UUID.randomUUID(), RUPEES), "late", null));

        assertThatThrownBy(() -> late.isDecided(move(INR, BOB), "asha", "why"))
                .isInstanceOf(NotOpen.class)
                .hasMessageContaining("resolves itself");
    }

    @Test
    void theSameDecisionAgainIsNoNewsAndAnotherOneIsRefused() {
        SettlementBreak found = missingInLedger(RUPEES);
        SettlementBreak resolved = found.decided(
                State.RESOLVED, new Decision(move(INR, BOB).describe(), "asha", "Erin's transfer", Samples.noon(DAY)));

        assertThat(found.isDecided(move(INR, BOB), "asha", "Erin's transfer")).isFalse();
        assertThat(resolved.isDecided(move(INR, BOB), "asha", "Erin's transfer"))
                .isTrue();
        assertThatThrownBy(() -> resolved.isDecided(move(INR, WRITE_OFF), "asha", "Erin's transfer"))
                .isInstanceOf(NotOpen.class);
        assertThatThrownBy(() -> resolved.isDecided(move(INR, BOB), "ravi", "Erin's transfer"))
                .isInstanceOf(NotOpen.class);
        assertThatThrownBy(() -> resolved.isDecided(move(INR, BOB), "asha", "another reason"))
                .isInstanceOf(NotOpen.class);
    }

    @Test
    void onlyTheOppositeAmountCancelsABreakOut() {
        SettlementBreak tooMuch = missingInLedger(RUPEES);
        SettlementBreak tooLittle = open(new Broken(
                Reason.MISSING_IN_PSP, null, book(DAY, ItemType.PAY_IN, UUID.randomUUID(), RUPEES), "missing", null));

        tooMuch.requireOffsetBy(tooLittle);
        assertThat(tooMuch.resolution(posting, new Offset(tooLittle.id()))).isEmpty();
        assertThatThrownBy(() -> tooMuch.requireOffsetBy(tooMuch)).isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> tooMuch.requireOffsetBy(missingInLedger(RUPEES)))
                .isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> tooLittle.requireOffsetBy(missingInLedger(Money.of(29_999, "INR"))))
                .isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> tooMuch.requireOffsetBy(
                        tooLittle.decided(State.RESOLVED, new Decision("x", "asha", "y", Samples.noon(DAY)))))
                .isInstanceOf(NotOpen.class);
    }

    @Test
    void moneyCannotGoBackIntoClearingOrStayInSuspense() {
        UUID account = UUID.randomUUID();

        assertThatThrownBy(() -> SettlementBreak.requireUsable(account, "PSP_CLEARING"))
                .isInstanceOf(InvalidResolution.class);
        assertThatThrownBy(() -> SettlementBreak.requireUsable(account, "SUSPENSE"))
                .isInstanceOf(InvalidResolution.class);
        SettlementBreak.requireUsable(account, "SETTLEMENT_BANK");
        SettlementBreak.requireUsable(account, "CUSTOMER_WALLET");
    }

    @Test
    void theNetOfADayGoesBetweenClearingAndTheBank() {
        AccountRef bank = new AccountRef.Own(SystemAccount.SETTLEMENT_BANK);
        TenantId tenant = new TenantId(UUID.randomUUID());

        Posting paidOut = Posting.settlement(posting, tenant, DAY, Money.of(115_000, "INR"));
        Posting collected = Posting.settlement(posting, tenant, DAY, Money.of(-5, "INR"));

        assertThat(paidOut.reference()).isEqualTo("settlement-2026-11-02-INR");
        assertThat(paidOut.purpose().ledgerType()).isEqualTo("SETTLEMENT");
        assertThat(paidOut.entries())
                .containsExactly(
                        new Entry(bank, Side.DEBIT, Money.of(115_000, "INR")),
                        new Entry(CLEARING, Side.CREDIT, Money.of(115_000, "INR")));
        assertThat(collected.entries())
                .containsExactly(
                        new Entry(CLEARING, Side.DEBIT, Money.of(5, "INR")),
                        new Entry(bank, Side.CREDIT, Money.of(5, "INR")));
    }

    private static Move move(CurrencyCode currency, AccountRef account) {
        return new Move(List.of(new Destination(currency, account)));
    }

    private static SettlementBreak missingInLedger(Money amount) {
        SettlementLine line = new SettlementLine(DAY, 9, "PSP-1009", null, ItemType.PAY_IN, amount);
        return open(new Broken(Reason.MISSING_IN_LEDGER, line, null, "unknown", null));
    }

    private static SettlementBreak open(Broken finding) {
        MatchKey key =
                finding.line() == null ? finding.book().key() : finding.line().key();
        return SettlementBreak.open(
                UUID.randomUUID(), new TenantId(UUID.randomUUID()), DAY, key, finding, Samples.noon(DAY));
    }
}
