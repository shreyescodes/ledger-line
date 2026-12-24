package dev.ledgerline.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.Posting.Side;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The entries of the worked examples in DOMAIN.md §11. */
class PostingTest {

    private static final UUID ALICE = UUID.randomUUID();
    private static final UUID BOB = UUID.randomUUID();
    private static final UUID CHAI = UUID.randomUUID();
    private static final UUID CLEARING = UUID.randomUUID();
    private static final UUID FEES = UUID.randomUUID();
    private static final Map<UUID, String> NAMES =
            Map.of(ALICE, "alice", BOB, "bob", CHAI, "chai", CLEARING, "clearing", FEES, "fees");

    @Test
    void e1TopUp() {
        assertThat(entries(terms(PaymentType.TOP_UP, null, ALICE, 100_000)))
                .containsExactly("TOP_UP", "DEBIT clearing 100000", "CREDIT alice 100000");
    }

    @Test
    void e2PersonToPerson() {
        assertThat(entries(terms(PaymentType.P2P, ALICE, BOB, 25_000)))
                .containsExactly("TRANSFER", "DEBIT alice 25000", "CREDIT bob 25000");
    }

    @Test
    void e3MerchantPaymentWithItsFee() {
        assertThat(entries(terms(PaymentType.PAYMENT, ALICE, CHAI, 40_000)))
                .containsExactly("PAYMENT", "DEBIT alice 40000", "CREDIT chai 39200", "CREDIT fees 800");
        assertThat(entries(terms(PaymentType.PAYMENT, null, CHAI, 99_999)))
                .containsExactly("PAYMENT", "DEBIT clearing 99999", "CREDIT chai 97999", "CREDIT fees 2000");
    }

    @Test
    void e4RefundGoesBackToWhereTheMoneyCameFrom() {
        PaymentTerms fromWallet = terms(PaymentType.PAYMENT, ALICE, CHAI, 40_000);
        PaymentTerms fromOutside = terms(PaymentType.PAYMENT, null, CHAI, 40_000);

        assertThat(entries(refund(fromWallet, 40_000)))
                .containsExactly("REFUND", "DEBIT chai 40000", "CREDIT alice 40000");
        assertThat(entries(refund(fromOutside, 10_000)))
                .containsExactly("REFUND", "DEBIT chai 10000", "CREDIT clearing 10000");
    }

    @Test
    void e5ChargebackAndDisputeFee() {
        Payment paid = Payment.initiated(terms(PaymentType.PAYMENT, null, CHAI, 99_999));
        Chargeback chargeback = Chargeback.received(
                UUID.randomUUID(), paid, Money.of(99_999, "INR"), Money.of(15_000, "INR"), Instant.EPOCH);

        assertThat(entries(Posting.chargeback(chargeback, CHAI, CLEARING)))
                .containsExactly("CHARGEBACK", "DEBIT chai 99999", "CREDIT clearing 99999");
        assertThat(entries(Posting.disputeFee(chargeback, CHAI, CLEARING)))
                .containsExactly("DISPUTE_FEE", "DEBIT chai 15000", "CREDIT clearing 15000");
    }

    @Test
    void payout() {
        assertThat(entries(terms(PaymentType.PAYOUT, CHAI, null, 5_000)))
                .containsExactly("PAYOUT", "DEBIT chai 5000", "CREDIT clearing 5000");
    }

    /** Invariant I17, down to the amounts whose fee rounds to nothing. */
    @ParameterizedTest
    @ValueSource(longs = {1, 24, 25, 26, 49, 50, 99, 12_345, 1_000_000_000_000L})
    void feeAndNetAlwaysMakeUpTheAmount(long amount) {
        Posting posting = Posting.of(terms(PaymentType.PAYMENT, ALICE, CHAI, amount), PostingTest::system);

        assertThat(posting.lines()).allMatch(line -> line.amount().isPositive());
        long credits = posting.lines().stream()
                .filter(line -> line.side() == Side.CREDIT)
                .mapToLong(line -> line.amount().amount())
                .sum();
        assertThat(credits).isEqualTo(amount);
        assertThat(posting.lines()).hasSize(amount < 25 ? 2 : 3);
    }

    private static PaymentTerms refund(PaymentTerms original, long amount) {
        return original.refund(new PaymentId(UUID.randomUUID()), Money.of(amount, "INR"), null, Instant.EPOCH);
    }

    private static List<String> entries(PaymentTerms terms) {
        return entries(Posting.of(terms, PostingTest::system));
    }

    private static List<String> entries(Posting posting) {
        return Stream.concat(
                        Stream.of(posting.type()),
                        posting.lines().stream()
                                .map(line -> line.side() + " " + NAMES.get(line.account()) + " "
                                        + line.amount().amount()))
                .toList();
    }

    private static UUID system(SystemAccount type) {
        return type == SystemAccount.PSP_CLEARING ? CLEARING : FEES;
    }

    private static PaymentTerms terms(PaymentType type, UUID payer, UUID payee, long amount) {
        return PaymentTerms.of(
                new PaymentId(UUID.randomUUID()),
                new TenantId(UUID.randomUUID()),
                type,
                payer,
                payee,
                Money.of(amount, "INR"),
                null,
                200,
                Instant.EPOCH);
    }
}
