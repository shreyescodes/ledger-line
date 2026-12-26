package dev.ledgerline.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.domain.LedgerTransaction.Entry;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What each of the ledger's transaction types means for the settlement, as in DOMAIN.md §11. */
class BookItemTest {

    private static final String REFERENCE = "0190b1d2-0000-7000-8000-000000000001";

    @ParameterizedTest
    @CsvSource({
        "TOP_UP, PSP_CLEARING, CUSTOMER_WALLET, PAY_IN, 500",
        "TRANSFER, CUSTOMER_WALLET, CUSTOMER_WALLET, ON_US, 0",
        "PAYMENT, CUSTOMER_WALLET, MERCHANT, ON_US, 0",
        "PAYMENT, PSP_CLEARING, MERCHANT, PAY_IN, 500",
        "REFUND, MERCHANT, CUSTOMER_WALLET, ON_US, 0",
        "REFUND, MERCHANT, PSP_CLEARING, PAY_OUT, -500",
        "PAYOUT, MERCHANT, PSP_CLEARING, PAY_OUT, -500",
        "CHARGEBACK, MERCHANT, PSP_CLEARING, CHARGEBACK, -500",
        "DISPUTE_FEE, MERCHANT, PSP_CLEARING, DISPUTE_FEE, -500",
    })
    void oneItemPerPayment(String ledgerType, String debit, String credit, ItemType type, long effect) {
        LedgerTransaction transaction =
                transaction(ledgerType, entry(debit, Side.DEBIT, 500), entry(credit, Side.CREDIT, 500));

        assertThat(BookItem.of(transaction)).singleElement().satisfies(item -> {
            assertThat(item.type()).isEqualTo(type);
            assertThat(item.amount()).isEqualTo(Money.of(500, "INR"));
            assertThat(item.effect()).isEqualTo(Money.of(effect, "INR"));
            assertThat(item.key()).hasToString(type + "/" + REFERENCE);
            assertThat(item.day()).isEqualTo(LocalDate.parse("2026-11-02"));
        });
    }

    @Test
    void theFeeIsPartOfWhatThePayerPaid() {
        LedgerTransaction onUs = transaction(
                "PAYMENT",
                entry("CUSTOMER_WALLET", Side.DEBIT, 40_000),
                entry("MERCHANT", Side.CREDIT, 39_200),
                entry("FEE_REVENUE", Side.CREDIT, 800));

        assertThat(BookItem.of(onUs))
                .singleElement()
                .extracting(BookItem::amount)
                .isEqualTo(Money.of(40_000, "INR"));
    }

    @Test
    void movementsThatHaveNothingToDoWithThePspAreLeftOut() {
        assertThat(BookItem.of(transaction(
                        "ADJUSTMENT", entry("SUSPENSE", Side.DEBIT, 500), entry("WRITE_OFF", Side.CREDIT, 500))))
                .isEmpty();
        assertThat(BookItem.of(transaction(
                        "REVERSAL",
                        entry("CUSTOMER_WALLET", Side.DEBIT, 500),
                        entry("CUSTOMER_WALLET", Side.CREDIT, 500))))
                .isEmpty();
    }

    @Test
    void whateverElseMovedClearingHasToBeExplained() {
        LedgerTransaction byHand =
                transaction("ADJUSTMENT", entry("SUSPENSE", Side.DEBIT, 500), entry("PSP_CLEARING", Side.CREDIT, 500));
        LedgerTransaction wrongWay =
                transaction("CHARGEBACK", entry("PSP_CLEARING", Side.DEBIT, 500), entry("MERCHANT", Side.CREDIT, 500));

        assertThat(BookItem.of(byHand)).singleElement().satisfies(item -> {
            assertThat(item.type()).isEqualTo(ItemType.OTHER);
            assertThat(item.effect()).isEqualTo(Money.of(-500, "INR"));
            assertThat(item.key()).hasToString("OTHER/tx:" + byHand.id());
        });
        assertThat(BookItem.of(wrongWay))
                .singleElement()
                .extracting(BookItem::type)
                .isEqualTo(ItemType.OTHER);
    }

    @Test
    void aPaymentWithoutAReferenceCanNeverMatch() {
        LedgerTransaction anonymous = new LedgerTransaction(
                UUID.randomUUID(),
                "TOP_UP",
                null,
                Instant.parse("2026-11-02T10:00:00Z"),
                List.of(entry("PSP_CLEARING", Side.DEBIT, 500), entry("CUSTOMER_WALLET", Side.CREDIT, 500)));

        assertThat(BookItem.of(anonymous))
                .singleElement()
                .extracting(BookItem::type)
                .isEqualTo(ItemType.OTHER);
    }

    @Test
    void twoCurrenciesAreTwoItems() {
        LedgerTransaction both = transaction(
                "SETTLEMENT",
                entry("SETTLEMENT_BANK", Side.DEBIT, 500),
                entry("PSP_CLEARING", Side.CREDIT, 500),
                new Entry("PSP_CLEARING", Side.DEBIT, Money.of(7, "USD")),
                new Entry("SETTLEMENT_BANK", Side.CREDIT, Money.of(7, "USD")));

        assertThat(BookItem.of(both))
                .extracting(BookItem::effect)
                .containsExactly(Money.of(-500, "INR"), Money.of(7, "USD"));
    }

    private static Entry entry(String account, Side side, long amount) {
        return new Entry(account, side, Money.of(amount, "INR"));
    }

    private static LedgerTransaction transaction(String type, Entry... entries) {
        return new LedgerTransaction(
                UUID.randomUUID(), type, REFERENCE, Instant.parse("2026-11-02T23:59:59.999Z"), List.of(entries));
    }
}
