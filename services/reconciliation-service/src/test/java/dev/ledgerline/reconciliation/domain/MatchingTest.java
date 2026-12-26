package dev.ledgerline.reconciliation.domain;

import static dev.ledgerline.reconciliation.domain.Samples.DAY;
import static dev.ledgerline.reconciliation.domain.Samples.book;
import static dev.ledgerline.reconciliation.domain.Samples.line;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.Candidates.OpenLine;
import dev.ledgerline.reconciliation.domain.Finding.Broken;
import dev.ledgerline.reconciliation.domain.Finding.Matched;
import dev.ledgerline.testsupport.property.PropertyCheck;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MatchingTest {

    private static final Money RUPEES = Money.of(100_000, "INR");
    private static final List<ItemType> TYPES =
            List.of(ItemType.PAY_IN, ItemType.PAY_OUT, ItemType.ON_US, ItemType.CHARGEBACK, ItemType.DISPUTE_FEE);

    private final Matching matching = new Matching(2);
    private final UUID payment = UUID.randomUUID();

    @Test
    void bothSidesSayTheSame() {
        SettlementLine line = line(DAY, 1, ItemType.PAY_IN, payment, RUPEES);
        BookItem book = book(DAY, ItemType.PAY_IN, payment, RUPEES);

        assertThat(decide(DAY, List.of(line), List.of(book))).containsExactly(new Matched(line, book));
    }

    @Test
    void theDayOnlyMattersWhileOneSideIsMissing() {
        SettlementLine late = line(DAY.plusDays(1), 1, ItemType.PAY_IN, payment, RUPEES);
        BookItem book = book(DAY, ItemType.PAY_IN, payment, RUPEES);

        assertThat(decide(DAY.plusDays(1), List.of(late), List.of(book))).containsExactly(new Matched(late, book));
    }

    @Test
    void anotherAmountParksTheDifference() {
        Broken payIn = onlyBreak(
                List.of(line(DAY, 1, ItemType.PAY_IN, payment, Money.of(100_100, "INR"))),
                List.of(book(DAY, ItemType.PAY_IN, payment, RUPEES)));
        Broken payOut = onlyBreak(
                List.of(line(DAY, 1, ItemType.PAY_OUT, payment, Money.of(100_100, "INR"))),
                List.of(book(DAY, ItemType.PAY_OUT, payment, RUPEES)));

        assertThat(payIn.reason()).isEqualTo(Reason.AMOUNT_MISMATCH);
        assertThat(payIn.explanation()).isEqualTo("the PSP settled INR 1001.00, the books have INR 1000.00");
        assertThat(payIn.left()).as("the PSP paid 100 too much").containsExactly(Money.of(-100, "INR"));
        assertThat(payOut.left()).as("the PSP took 100 too much").containsExactly(Money.of(100, "INR"));
    }

    @Test
    void anotherCurrencyParksBothSides() {
        Broken found = onlyBreak(
                List.of(line(DAY, 1, ItemType.PAY_IN, payment, Money.of(100_000, "USD"))),
                List.of(book(DAY, ItemType.PAY_IN, payment, RUPEES)));

        assertThat(found.reason()).isEqualTo(Reason.CURRENCY_MISMATCH);
        assertThat(found.left()).containsExactlyInAnyOrder(RUPEES, Money.of(-100_000, "USD"));
    }

    @Test
    void theSecondLineForTheSamePaymentIsADuplicate() {
        SettlementLine first = line(DAY, 1, ItemType.PAY_IN, payment, RUPEES);
        SettlementLine second = line(DAY, 2, ItemType.PAY_IN, payment, RUPEES);
        BookItem book = book(DAY, ItemType.PAY_IN, payment, RUPEES);

        List<Finding> findings = decide(DAY, List.of(first, second), List.of(book));

        assertThat(findings.getFirst()).isEqualTo(new Matched(first, book));
        assertThat(findings.getLast()).isInstanceOfSatisfying(Broken.class, extra -> {
            assertThat(extra.reason()).isEqualTo(Reason.DUPLICATE_IN_PSP);
            assertThat(extra.line()).isEqualTo(second);
            assertThat(extra.explanation()).contains("line 1 of 2026-11-02");
            assertThat(extra.left()).containsExactly(RUPEES.negate());
        });
    }

    @Test
    void ofTwoLinesTheOneThatAgreesWithTheBooksIsTheRealOne() {
        SettlementLine wrong = line(DAY, 1, ItemType.PAY_IN, payment, Money.of(1, "INR"));
        SettlementLine right = line(DAY, 2, ItemType.PAY_IN, payment, RUPEES);
        BookItem book = book(DAY, ItemType.PAY_IN, payment, RUPEES);

        assertThat(decide(DAY, List.of(wrong, right), List.of(book)))
                .contains(new Matched(right, book))
                .hasSize(2);
    }

    @Test
    void aLineForSomethingThatWasMatchedBeforeIsADuplicateToo() {
        SettlementLine again = line(DAY.plusDays(1), 1, ItemType.PAY_IN, payment, RUPEES);

        List<Finding> findings = matching.decide(
                new Candidates(again.key(), List.of(coming(again)), List.of(), true, null, null), DAY.plusDays(1));

        assertThat(findings)
                .singleElement()
                .isInstanceOfSatisfying(
                        Broken.class, extra -> assertThat(extra.reason()).isEqualTo(Reason.DUPLICATE_IN_PSP));
    }

    @Test
    void aMissingLineIsOnlyLateForTwoDays() {
        BookItem book = book(DAY, ItemType.PAY_IN, payment, RUPEES);

        assertThat(reasonOn(DAY, List.of(), List.of(book))).isEqualTo(Reason.TIMING_DIFF);
        assertThat(reasonOn(DAY.plusDays(1), List.of(), List.of(book))).isEqualTo(Reason.TIMING_DIFF);
        assertThat(reasonOn(DAY.plusDays(2), List.of(), List.of(book))).isEqualTo(Reason.MISSING_IN_PSP);
    }

    @Test
    void aMissingTransactionIsOnlyLateIfItMayStillCome() {
        SettlementLine line = line(DAY, 1, ItemType.PAY_IN, payment, RUPEES);
        OpenLine coming = coming(line);
        OpenLine hopeless = new OpenLine(line, Outlook.NOT_COMING, "payment-service doesn't know it");

        assertThat(reason(coming, DAY)).isEqualTo(Reason.TIMING_DIFF);
        assertThat(reason(coming, DAY.plusDays(1))).isEqualTo(Reason.TIMING_DIFF);
        assertThat(reason(coming, DAY.plusDays(2))).isEqualTo(Reason.MISSING_IN_LEDGER);
        assertThat(reason(hopeless, DAY)).isEqualTo(Reason.MISSING_IN_LEDGER);
    }

    @Test
    void nothingIsParkedWhileTheOtherSideMayCome() {
        BookItem book = book(DAY, ItemType.PAY_IN, payment, RUPEES);

        assertThat(onlyBreak(List.of(), List.of(book)).left()).isEmpty();
    }

    @Test
    void nothingIsEverParkedForPaymentsOnUs() {
        SettlementLine line = line(DAY, 1, ItemType.ON_US, payment, Money.of(1, "INR"));
        BookItem book = book(DAY, ItemType.ON_US, payment, RUPEES);

        Broken found = onlyBreak(List.of(line), List.of(book));

        assertThat(found.reason()).isEqualTo(Reason.AMOUNT_MISMATCH);
        assertThat(found.left()).isEmpty();
    }

    @Test
    void anUnexplainedMovementIsNeverJustLate() {
        BookItem byHand = new BookItem(
                UUID.randomUUID(),
                ItemType.OTHER,
                "by-hand",
                RUPEES,
                RUPEES.negate(),
                MatchKey.unmatchable(UUID.randomUUID()),
                Samples.noon(DAY));

        Broken found = onlyBreak(List.of(), List.of(byHand));

        assertThat(found.reason()).isEqualTo(Reason.MISSING_IN_PSP);
        assertThat(found.left()).containsExactly(RUPEES.negate());
    }

    @Test
    void theOtherSideOfSomethingGivenUpDoesNotWaitAgain() {
        UUID other = UUID.randomUUID();
        SettlementLine line = line(DAY, 1, ItemType.PAY_IN, payment, RUPEES);
        BookItem book = book(DAY, ItemType.PAY_IN, payment, RUPEES);

        assertThat(matching.decide(
                        new Candidates(line.key(), List.of(coming(line)), List.of(), false, other, null), DAY))
                .singleElement()
                .isInstanceOfSatisfying(Broken.class, found -> {
                    assertThat(found.reason()).isEqualTo(Reason.MISSING_IN_LEDGER);
                    assertThat(found.related()).isEqualTo(other);
                });
        assertThat(matching.decide(new Candidates(book.key(), List.of(), List.of(book), false, null, other), DAY))
                .singleElement()
                .isInstanceOfSatisfying(Broken.class, found -> {
                    assertThat(found.reason()).isEqualTo(Reason.MISSING_IN_PSP);
                    assertThat(found.related()).isEqualTo(other);
                });
    }

    /**
     * Whatever the two sides look like: every line and transaction is in exactly one finding, and what
     * they leave in PSP_CLEARING is either parked or still waited for.
     */
    @Test
    void nothingIsForgottenAndNoMoneyGetsLost() {
        PropertyCheck.forAll(MatchingTest::anything).tries(2_000).check(candidates -> {
            List<Finding> findings = matching.decide(candidates, DAY);

            assertThat(findings.stream().map(Finding::line).filter(Objects::nonNull))
                    .containsExactlyInAnyOrderElementsOf(
                            candidates.lines().stream().map(OpenLine::line).toList());
            assertThat(findings.stream().map(Finding::book).filter(Objects::nonNull))
                    .containsExactlyInAnyOrderElementsOf(candidates.books());

            Map<CurrencyCode, Long> left = new TreeMap<>((a, b) -> a.code().compareTo(b.code()));
            candidates.books().forEach(book -> add(left, book.effect()));
            candidates.lines().forEach(open -> add(left, open.line().effect().negate()));
            for (Finding finding : findings) {
                if (finding instanceof Broken broken) {
                    broken.left().forEach(parked -> add(left, parked.negate()));
                    if (broken.reason() == Reason.TIMING_DIFF) {
                        assertThat(broken.line() == null || broken.book() == null)
                                .isTrue();
                        if (broken.book() != null) {
                            add(left, broken.book().effect().negate());
                        }
                        if (broken.line() != null) {
                            add(left, broken.line().effect());
                        }
                    }
                }
            }
            assertThat(left.values()).allMatch(amount -> amount == 0);
        });
    }

    private static Candidates anything(SplittableRandom random) {
        UUID id = new UUID(random.nextLong(), random.nextLong());
        ItemType type = TYPES.get(random.nextInt(TYPES.size()));
        List<OpenLine> lines = new ArrayList<>();
        int lineCount = random.nextInt(4);
        for (int number = 1; number <= lineCount; number++) {
            SettlementLine line = line(DAY.minusDays(random.nextInt(4)), number, type, id, money(random));
            lines.add(new OpenLine(line, random.nextBoolean() ? Outlook.COMING : Outlook.NOT_COMING, null));
        }
        List<BookItem> books = new ArrayList<>();
        int bookCount = random.nextInt(3);
        for (int i = 0; i < bookCount; i++) {
            books.add(book(DAY.minusDays(random.nextInt(4)), type, id, money(random)));
        }
        return new Candidates(
                MatchKey.of(type, id.toString()),
                lines,
                books,
                random.nextInt(4) == 0,
                random.nextInt(4) == 0 ? id : null,
                random.nextInt(4) == 0 ? id : null);
    }

    private static Money money(SplittableRandom random) {
        return Money.of(random.nextLong(1, 4), random.nextInt(4) == 0 ? "USD" : "INR");
    }

    private static void add(Map<CurrencyCode, Long> sums, Money amount) {
        sums.merge(amount.currency(), amount.amount(), Long::sum);
    }

    private static OpenLine coming(SettlementLine line) {
        return new OpenLine(line, Outlook.COMING, "it is being posted");
    }

    private Reason reason(OpenLine open, LocalDate day) {
        List<Finding> findings =
                matching.decide(new Candidates(open.line().key(), List.of(open), List.of(), false, null, null), day);
        return ((Broken) findings.getFirst()).reason();
    }

    private Reason reasonOn(LocalDate day, List<SettlementLine> lines, List<BookItem> books) {
        return ((Broken) decide(day, lines, books).getFirst()).reason();
    }

    private Broken onlyBreak(List<SettlementLine> lines, List<BookItem> books) {
        List<Finding> findings = decide(DAY, lines, books);
        assertThat(findings).hasSize(1);
        return (Broken) findings.getFirst();
    }

    private List<Finding> decide(LocalDate day, List<SettlementLine> lines, List<BookItem> books) {
        MatchKey key =
                lines.isEmpty() ? books.getFirst().key() : lines.getFirst().key();
        return matching.decide(
                new Candidates(key, lines.stream().map(MatchingTest::coming).toList(), books, false, null, null), day);
    }
}
