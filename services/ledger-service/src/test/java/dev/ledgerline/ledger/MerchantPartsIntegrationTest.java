package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.AccountView;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.InvariantVerifier;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.PostingContentionException;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.InsufficientFundsException;
import dev.ledgerline.ledger.domain.InvalidPartsException;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

/** A busy merchant's account shares its postings among parts, and can still spend all of its money (ADR-0048). */
@LedgerIntegrationTest
class MerchantPartsIntegrationTest {

    private static final int PARTS = 4;

    @Autowired
    private LedgerService ledger;

    @Autowired
    private HoldService holds;

    @Autowired
    private List<PostingStrategy> strategies;

    @Autowired
    private InvariantVerifier verifier;

    @Autowired
    private JdbcClient jdbc;

    private Books books;
    private Account payer;
    private Account merchant;

    @BeforeEach
    void open() {
        books = new Books(ledger);
        payer = books.open(AccountType.CUSTOMER_WALLET, "INR");
        merchant = books.open(AccountType.MERCHANT, "INR");
        books.fund(payer, 1_000_000);
    }

    @ParameterizedTest
    @EnumSource(PostingStrategyName.class)
    void concurrentPaymentsShareThePartsAndAddUp(PostingStrategyName name) throws Exception {
        PostingStrategy strategy = strategies.stream()
                .filter(one -> one.name() == name)
                .findFirst()
                .orElseThrow();
        share(PARTS);
        Callable<PostedTransaction> payment = () -> untilPosted(strategy, books.transfer(payer, merchant, 1_000));

        List<PostedTransaction> posted = Together.run(8, Collections.nCopies(80, payment));

        AccountView view = view();
        assertThat(view.balance().ledger()).isEqualTo(inr(80_000));
        assertThat(view.parts()).hasSize(PARTS).startsWith(merchant.id()).doesNotHaveDuplicates();
        Set<AccountId> used = new HashSet<>();
        posted.forEach(one -> used.add(one.entries().getLast().account()));
        // By chance, one part in four stays empty once in ten billion runs.
        assertThat(used).containsExactlyInAnyOrderElementsOf(view.parts());
        assertHealthy();
    }

    @Test
    void aRefundCanSpendTheMoneyOfAllParts() {
        share(PARTS);
        pay(40);
        assertThat(ownBalance()).as("a part alone doesn't have enough").isLessThan(40_000);

        Hold hold = holds.authorize(books.tenant, merchant.id(), inr(40_000), null, null);

        assertThat(hold.accountId()).isEqualTo(merchant.id());
        assertThat(ownBalance()).isEqualTo(40_000);
        assertThat(view().balance().available()).isEqualTo(inr(0));
        assertThat(view().balance().ledger()).as("collecting moves nothing out").isEqualTo(inr(40_000));
        assertThat(consolidations()).isEqualTo(1);

        holds.capture(hold.id(), books.transfer(merchant, payer, 40_000));

        assertThat(view().balance().ledger()).isEqualTo(inr(0));
        assertThat(view().balance().held()).isZero();
        assertHealthy();
    }

    @Test
    void moneyIsOnlyCollectedWhenItIsNeeded() {
        share(PARTS);
        pay(40);
        holds.authorize(books.tenant, merchant.id(), inr(40_000), null, null);
        pay(40);

        holds.authorize(books.tenant, merchant.id(), inr(1), null, null);
        long collected = consolidations();
        Hold next = holds.authorize(books.tenant, merchant.id(), inr(1), null, null);

        assertThat(consolidations()).as("the first one left enough").isEqualTo(collected);
        holds.voidHold(books.tenant, next.id());
        assertHealthy();
    }

    @Test
    void aHoldForMoreThanAllPartsHaveIsRefusedAndMovesNothing() {
        share(PARTS);
        pay(40);

        assertThatThrownBy(() -> holds.authorize(books.tenant, merchant.id(), inr(40_001), null, null))
                .isInstanceOf(InsufficientFundsException.class)
                .hasMessageContaining("INR 400.00 available");

        assertThat(consolidations()).isZero();
        assertThat(view().balance().held()).isZero();
        assertHealthy();
    }

    /** A chargeback takes money from one part, even below zero. What counts is what all of them have. */
    @Test
    void aPartBelowZeroCountsToo() {
        share(PARTS);
        pay(40);
        AccountId negative = view().parts().get(2);
        ledger.post(new TransactionDraft(
                books.tenant,
                TransactionType.CHARGEBACK,
                null,
                List.of(EntryDraft.debit(negative, inr(39_000)), EntryDraft.credit(payer.id(), inr(39_000)))));
        assertThat(ledger.account(books.tenant, negative).balance().ledger().isNegative())
                .isTrue();
        assertThat(view().balance().ledger()).isEqualTo(inr(1_000));

        assertThatThrownBy(() -> holds.authorize(books.tenant, merchant.id(), inr(1_001), null, null))
                .isInstanceOf(InsufficientFundsException.class);
        holds.authorize(books.tenant, merchant.id(), inr(1_000), null, null);

        assertThat(view().balance().available()).isEqualTo(inr(0));
        assertHealthy();
    }

    @Test
    void theNumberOfPartsCanGoDownAndTheirMoneyStays() {
        share(PARTS);
        pay(40);
        share(1);

        Set<AccountId> used = new HashSet<>();
        for (int i = 0; i < 20; i++) {
            used.add(ledger.post(books.transfer(payer, merchant, 1_000))
                    .entries()
                    .getLast()
                    .account());
        }

        assertThat(used).containsExactly(merchant.id());
        assertThat(view().balance().ledger()).isEqualTo(inr(60_000));
        holds.authorize(books.tenant, merchant.id(), inr(60_000), null, null);
        assertHealthy();
    }

    /** Payments, refunds and changes of the number at once: no money appears, vanishes or is reserved twice. */
    @Test
    void everythingAtOnce() throws Exception {
        share(PARTS);
        pay(20);
        Random random = new Random(7);
        List<Callable<Integer>> work = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            long amount = 1L + random.nextInt(3_000);
            int parts = 1 + random.nextInt(8);
            work.add(
                    switch (i % 10) {
                        case 0 ->
                            () -> {
                                share(parts);
                                return 0;
                            };
                        case 1, 2, 3 -> () -> refund(amount);
                        default ->
                            () -> {
                                ledger.post(books.transfer(payer, merchant, 1_000));
                                return 1_000;
                            };
                    });
        }

        long moved =
                Together.run(16, work).stream().mapToLong(Integer::longValue).sum();

        assertThat(view().balance().ledger()).isEqualTo(inr(20_000 + moved));
        assertThat(view().balance().held()).isZero();
        assertThat(view().balance().ledger().isNegative()).isFalse();
        assertHealthy();
    }

    @Test
    void onlyMerchantsGetPartsOnRequest() {
        share(PARTS);
        AccountId part = view().parts().get(1);
        Account fees = ledger.systemAccount(books.tenant, AccountType.FEE_REVENUE, CurrencyCode.of("INR"));

        for (AccountId other : List.of(payer.id(), fees.id(), part)) {
            assertThatThrownBy(() -> ledger.shareAmongParts(books.tenant, other, 2))
                    .isInstanceOf(InvalidPartsException.class);
        }
        for (int number : new int[] {0, 17}) {
            assertThatThrownBy(() -> ledger.shareAmongParts(books.tenant, merchant.id(), number))
                    .isInstanceOf(InvalidPartsException.class);
        }
        assertThat(view().parts()).hasSize(PARTS);
    }

    @Test
    void theDatabaseRefusesPartsWhereTheyDoNotBelong() {
        share(PARTS);
        UUID part = view().parts().get(1).value();

        assertThatThrownBy(() -> setParts(payer.id().value(), 2))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("only_fees_and_merchants_have_parts");
        assertThatThrownBy(() -> setParts(part, 2))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("parts_are_counted");
        assertThatThrownBy(() -> setParts(merchant.id().value(), 17))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("parts_are_counted");
    }

    private void setParts(UUID account, int parts) {
        jdbc.sql("UPDATE account SET parts = :parts WHERE id = :id")
                .param("parts", parts)
                .param("id", account)
                .update();
    }

    /** @return what it took from the merchant, as a negative number; 0 if there wasn't enough */
    private int refund(long amount) {
        Hold hold;
        try {
            hold = holds.authorize(books.tenant, merchant.id(), inr(amount), null, null);
        } catch (InsufficientFundsException e) {
            return 0;
        }
        holds.capture(hold.id(), books.transfer(merchant, payer, amount));
        return Math.toIntExact(-amount);
    }

    private void pay(int times) {
        for (int i = 0; i < times; i++) {
            ledger.post(books.transfer(payer, merchant, 1_000));
        }
    }

    private void share(int parts) {
        ledger.shareAmongParts(books.tenant, merchant.id(), parts);
    }

    private AccountView view() {
        return ledger.account(books.tenant, merchant.id());
    }

    /** What is on the account itself, without its parts. */
    private long ownBalance() {
        return jdbc.sql("SELECT -raw_balance FROM account_balance WHERE account_id = :id")
                .param("id", merchant.id().value())
                .query(Long.class)
                .single();
    }

    private long consolidations() {
        return jdbc.sql("SELECT count(*) FROM ledger_transaction WHERE tenant_id = :tenant AND type = 'CONSOLIDATION'")
                .param("tenant", books.tenant.value())
                .query(Long.class)
                .single();
    }

    /** Two of the strategies give up after some lost races, as they should, and the caller tries again. */
    private static PostedTransaction untilPosted(PostingStrategy strategy, TransactionDraft draft) {
        while (true) {
            try {
                return strategy.post(draft);
            } catch (PostingContentionException e) {
                Thread.onSpinWait();
            }
        }
    }

    private static Money inr(long amount) {
        return Money.of(amount, "INR");
    }

    private void assertHealthy() {
        assertThat(verifier.verify(books.tenant).violations().values()).containsOnly(0L);
    }
}
