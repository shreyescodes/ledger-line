package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.AccountStore;
import dev.ledgerline.ledger.application.AccountView;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.InvariantVerifier;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.PostingContentionException;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.application.StatementLine;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionType;
import java.time.Instant;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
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

/** The account for fees shares its postings among parts, and to everybody else it stays one account (ADR-0047). */
@LedgerIntegrationTest
@WithFeeParts
class FeePartsIntegrationTest {

    private static final CurrencyCode INR = CurrencyCode.of("INR");
    private static final int PARTS = 4;

    @Autowired
    private LedgerService ledger;

    @Autowired
    private HoldService holds;

    @Autowired
    private AccountStore accounts;

    @Autowired
    private List<PostingStrategy> strategies;

    @Autowired
    private InvariantVerifier verifier;

    @Autowired
    private IdGenerator ids;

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
        AccountId fees = fees().id();
        Callable<PostedTransaction> payment = () -> untilPosted(strategy, payment(fees));

        List<PostedTransaction> posted = Together.run(8, Collections.nCopies(80, payment));

        AccountView view = ledger.account(books.tenant, fees);
        assertThat(view.balance().ledger()).as("the whole account").isEqualTo(inr(80 * 20));
        assertThat(view.balance().version()).as("one per entry").isEqualTo(80);
        assertThat(view.parts()).hasSize(PARTS).startsWith(fees).doesNotHaveDuplicates();
        Set<AccountId> used = new HashSet<>();
        posted.forEach(one -> used.add(one.entries().getLast().account()));
        // By chance, one part in four stays empty once in ten billion runs.
        assertThat(used).containsExactlyInAnyOrderElementsOf(view.parts());
        long lines = view.parts().stream()
                .flatMap(part -> ledger.statement(books.tenant, part, 0, 200).lines().stream())
                .map(StatementLine::transactionId)
                .distinct()
                .count();
        assertThat(lines).as("each payment is on one part's statement").isEqualTo(80);
        assertHealthy();
    }

    @Test
    void anAccountFromBeforeGetsItsPartsWhenSomebodyAsksForIt() throws Exception {
        Account old = accountWithoutParts();
        for (int i = 0; i < 10; i++) {
            ledger.post(payment(old.id()));
        }
        assertThat(ledger.account(books.tenant, old.id()).parts())
                .as("until then it does the work alone")
                .isEmpty();
        assertThat(ledger.account(books.tenant, old.id()).balance().ledger()).isEqualTo(inr(200));

        List<AccountId> found = Together.run(20, Collections.nCopies(20, () -> fees().id()));

        assertThat(found).as("still the same account").containsOnly(old.id());
        AccountView view = ledger.account(books.tenant, old.id());
        assertThat(view.parts()).as("nobody opened a part twice").hasSize(PARTS);
        assertThat(view.balance().ledger()).isEqualTo(inr(200));
        assertHealthy();
    }

    @Test
    void capturingAPaymentWithAFeeUsesTheParts() {
        AccountId fees = fees().id();
        Set<AccountId> used = new HashSet<>();
        for (int i = 0; i < 40; i++) {
            Hold hold = holds.authorize(books.tenant, payer.id(), inr(1_000), null, null);
            used.add(holds.capture(hold.id(), payment(fees))
                    .transaction()
                    .entries()
                    .getLast()
                    .account());
        }

        assertThat(used).hasSizeGreaterThan(1);
        assertThat(ledger.account(books.tenant, fees).balance().ledger()).isEqualTo(inr(40 * 20));
        assertHealthy();
    }

    /** A hold reserves money on one balance, so the capture has to take it from there and not from a part. */
    @Test
    void aHoldOnTheAccountForFeesIsCapturedWhereItIs() {
        Account old = accountWithoutParts();
        books.fund(old, 100_000);
        assertThat(ledger.account(books.tenant, fees().id()).parts()).hasSize(PARTS);
        for (int i = 0; i < 12; i++) {
            Hold hold = holds.authorize(books.tenant, old.id(), inr(100), null, null);
            TransactionDraft payout = new TransactionDraft(
                    books.tenant,
                    TransactionType.ADJUSTMENT,
                    null,
                    List.of(EntryDraft.debit(old.id(), inr(100)), EntryDraft.credit(merchant.id(), inr(100))));
            PostedTransaction posted = holds.capture(hold.id(), payout).transaction();
            assertThat(posted.entries().getFirst().account()).isEqualTo(old.id());
        }
        assertHealthy();
    }

    @Test
    void theDatabaseOnlyKnowsPartsOfTheAccountForFees() {
        UUID fees = fees().id().value();

        assertThatThrownBy(() -> insertPart("PSP_CLEARING", "INR", fees, 9))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("only_fees_and_merchants_have_parts");
        assertThatThrownBy(() -> insertPart("FEE_REVENUE", "INR", fees, 16))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("parts_are_numbered");
        assertThatThrownBy(() -> insertPart("FEE_REVENUE", "USD", fees, 9))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("part_of_the_same_books");
        assertThatThrownBy(() -> insertPart("FEE_REVENUE", "INR", fees, 1))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("account_part_idx");
        assertThatThrownBy(() -> insertPart("FEE_REVENUE", "INR", null, null))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("account_system_type_idx");
    }

    private void insertPart(String type, String currency, UUID partOf, Integer part) {
        jdbc.sql("""
                        INSERT INTO account (id, tenant_id, type, currency, created_at, part_of, part)
                        VALUES (:id, :tenant, :type, :currency, now(), :partOf, :part)
                        """)
                .param("id", UUID.randomUUID())
                .param("tenant", books.tenant.value())
                .param("type", type)
                .param("currency", currency)
                .param("partOf", partOf)
                .param("part", part)
                .update();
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

    /** As it was before accounts had parts. */
    private Account accountWithoutParts() {
        Account account =
                new Account(new AccountId(ids.next()), books.tenant, AccountType.FEE_REVENUE, INR, null, Instant.now());
        accounts.create(account);
        return account;
    }

    private Account fees() {
        return ledger.systemAccount(books.tenant, AccountType.FEE_REVENUE, INR);
    }

    /** 1,000 from the payer, of which 20 are the fee, always the last entry. */
    private TransactionDraft payment(AccountId fees) {
        return new TransactionDraft(
                books.tenant,
                TransactionType.PAYMENT,
                null,
                List.of(
                        EntryDraft.debit(payer.id(), inr(1_000)),
                        EntryDraft.credit(merchant.id(), inr(980)),
                        EntryDraft.credit(fees, inr(20))));
    }

    private static Money inr(long amount) {
        return Money.of(amount, "INR");
    }

    private void assertHealthy() {
        assertThat(verifier.verify(books.tenant).violations().values()).containsOnly(0L);
    }
}
