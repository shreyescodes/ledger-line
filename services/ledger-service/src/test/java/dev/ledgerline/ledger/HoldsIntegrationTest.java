package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.AccountStore;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.HoldStore;
import dev.ledgerline.ledger.application.InvariantReport;
import dev.ledgerline.ledger.application.InvariantVerifier;
import dev.ledgerline.ledger.application.LedgerEvents;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.PostingContentionException;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldNotActiveException;
import dev.ledgerline.ledger.domain.HoldStatus;
import dev.ledgerline.ledger.domain.InsufficientFundsException;
import dev.ledgerline.testsupport.tenant.Unscoped;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Holds against real Postgres, alone and racing each other, with every posting strategy. */
@LedgerIntegrationTest
class HoldsIntegrationTest {

    private enum Outcome {
        DONE,
        REFUSED,
        ALREADY_RESOLVED,
        GAVE_UP
    }

    @Autowired
    private LedgerEvents events;

    @Autowired
    private LedgerService ledger;

    @Autowired
    private List<PostingStrategy> strategies;

    @Autowired
    private HoldStore holdStore;

    @Autowired
    private AccountStore accountStore;

    @Autowired
    private IdGenerator ids;

    @Autowired
    private Clock clock;

    @Autowired
    private InvariantVerifier verifier;

    @Autowired
    private JdbcClient jdbc;

    private Books books;
    private Account alice;
    private Account chai;

    @BeforeEach
    void setUp() {
        books = new Books(ledger);
        alice = books.open(AccountType.CUSTOMER_WALLET, "INR");
        chai = books.open(AccountType.MERCHANT, "INR");
        books.fund(alice, 10_000);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(PostingStrategyName.class)
    void heldMoneyCanNotBeSpentUntilTheHoldIsVoided(PostingStrategyName name) {
        PostingStrategy strategy = strategy(name);
        HoldService holds = holds(strategy, clock);
        Hold hold = holds.authorize(books.tenant, alice.id(), inr(8_000), "pay_1", null);

        assertBalance(alice, 10_000, 8_000);
        assertThatThrownBy(() -> strategy.post(books.transfer(alice, chai, 2_001)))
                .isInstanceOf(InsufficientFundsException.class);
        strategy.post(books.transfer(alice, chai, 2_000));
        assertBalance(alice, 8_000, 8_000);

        assertThat(holds.voidHold(books.tenant, hold.id()).status()).isEqualTo(HoldStatus.VOIDED);
        assertBalance(alice, 8_000, 0);
        strategy.post(books.transfer(alice, chai, 8_000));
        assertInvariants();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(PostingStrategyName.class)
    void aPartialCaptureReleasesTheRest(PostingStrategyName name) {
        HoldService holds = holds(strategy(name), clock);
        Hold hold = holds.authorize(books.tenant, alice.id(), inr(8_000), "pay_1", null);

        HoldService.Capture capture = holds.capture(hold.id(), books.transfer(alice, chai, 5_000));

        assertThat(capture.hold().capturedBy()).isEqualTo(capture.transaction().id());
        assertBalance(alice, 5_000, 0);
        assertBalance(chai, 5_000, 0);
        assertThat(holds.hold(books.tenant, hold.id()).status()).isEqualTo(HoldStatus.CAPTURED);
        assertInvariants();
    }

    @Test
    void aRefusedCaptureLeavesTheHoldAlone() {
        HoldService holds = holds(strategy(PostingStrategyName.ORDERED_LOCKS), clock);
        Hold hold = holds.authorize(books.tenant, alice.id(), inr(3_000), "pay_1", null);

        assertThatThrownBy(() -> holds.capture(hold.id(), books.transfer(alice, chai, 3_001)))
                .hasMessageContaining("at most INR 30.00");

        assertThat(holds.hold(books.tenant, hold.id()).status()).isEqualTo(HoldStatus.ACTIVE);
        assertBalance(alice, 10_000, 3_000);
    }

    @Test
    void onlyHoldsWithAnExpiryThatHasPassedExpire() {
        PostingStrategy strategy = strategy(PostingStrategyName.ORDERED_LOCKS);
        HoldService holds = holds(strategy, clock);
        Instant soon = Instant.now(clock).plus(Duration.ofHours(1));
        Hold due = holds.authorize(books.tenant, alice.id(), inr(1_000), "queued", soon);
        Hold notDue = holds.authorize(books.tenant, alice.id(), inr(2_000), "queued", soon.plus(Duration.ofDays(9)));
        Hold submitted = holds.authorize(books.tenant, alice.id(), inr(4_000), "sent_to_psp", null);

        HoldService later = holds(strategy, Clock.offset(clock, Duration.ofHours(2)));
        Unscoped.run(() -> later.expireDue(100));

        assertThat(holds.hold(books.tenant, due.id()).status()).isEqualTo(HoldStatus.EXPIRED);
        assertThat(holds.hold(books.tenant, notDue.id()).status()).isEqualTo(HoldStatus.ACTIVE);
        assertThat(holds.hold(books.tenant, submitted.id()).status()).isEqualTo(HoldStatus.ACTIVE);
        assertBalance(alice, 10_000, 6_000);
        assertInvariants();
    }

    @Test
    void oneBrokenHoldDoesNotBlockTheExpiryOfTheOthers() {
        PostingStrategy strategy = strategy(PostingStrategyName.ORDERED_LOCKS);
        HoldService holds = holds(strategy, clock);
        Instant soon = Instant.now(clock).plus(Duration.ofHours(1));
        Account bob = books.open(AccountType.CUSTOMER_WALLET, "INR");
        books.fund(bob, 1_000);
        Hold broken = holds.authorize(books.tenant, alice.id(), inr(1_000), "broken", soon);
        Hold healthy = holds.authorize(books.tenant, bob.id(), inr(1_000), "healthy", soon.plusSeconds(1));
        setHeld(alice, 0); // the projection lost track of the hold, so it can't be released

        HoldService later = holds(strategy, Clock.offset(clock, Duration.ofHours(2)));
        assertThatThrownBy(() -> Unscoped.call(() -> later.expireDue(100)))
                .hasMessageContaining(broken.id().toString());

        assertThat(holds.hold(books.tenant, healthy.id()).status()).isEqualTo(HoldStatus.EXPIRED);
        assertThat(holds.hold(books.tenant, broken.id()).status()).isEqualTo(HoldStatus.ACTIVE);
        assertThat(verifier.verify(books.tenant).violations())
                .as("the verifier notices the broken projection")
                .containsEntry(InvariantReport.HELD_MATCHES_ACTIVE_HOLDS, 1L);
        setHeld(alice, 1_000);
        assertThat(Unscoped.call(() -> later.expireDue(100))).isEqualTo(1);
        assertInvariants();
    }

    /** Capture, void and expiry all go for the same hold at the same moment: exactly one may win. */
    @ParameterizedTest(name = "{0}")
    @EnumSource(PostingStrategyName.class)
    void racingResolutionsHaveExactlyOneWinner(PostingStrategyName name) throws Exception {
        PostingStrategy strategy = strategy(name);
        HoldService holds = holds(strategy, clock);
        HoldService later = holds(strategy, Clock.offset(clock, Duration.ofHours(2)));
        Instant soon = Instant.now(clock).plus(Duration.ofHours(1));

        for (int round = 0; round < 15; round++) {
            Hold hold = holds.authorize(books.tenant, alice.id(), inr(100), "race", soon);
            List<Outcome> outcomes = Together.run(
                    7,
                    List.of(
                            attempt(() -> holds.capture(hold.id(), books.transfer(alice, chai, 100))),
                            attempt(() -> holds.capture(hold.id(), books.transfer(alice, chai, 60))),
                            attempt(() -> holds.voidHold(books.tenant, hold.id())),
                            attempt(() -> holds.voidHold(books.tenant, hold.id())),
                            expiry(later),
                            expiry(later)));

            assertThat(Collections.frequency(outcomes, Outcome.DONE))
                    .as("winners in round %d: %s", round, outcomes)
                    .isEqualTo(1);
            assertThat(balance(alice).held()).isZero();
        }
        assertInvariants();
    }

    /** Many holds for the last of the money: the balance decides how many fit, never more. */
    @ParameterizedTest(name = "{0}")
    @EnumSource(PostingStrategyName.class)
    void concurrentHoldsNeverReserveMoreThanThereIs(PostingStrategyName name) throws Exception {
        HoldService holds = holds(strategy(name), clock);
        List<Callable<Outcome>> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            tasks.add(attempt(() -> holds.authorize(books.tenant, alice.id(), inr(3_000), "greedy", null)));
        }

        List<Outcome> outcomes = Together.run(25, tasks);

        assertThat(Collections.frequency(outcomes, Outcome.DONE)).isEqualTo(3); // 3 x 3,000 of 10,000
        assertBalance(alice, 10_000, 9_000);
        assertInvariants();
    }

    /** Everything at once on a few accounts: authorize, capture, void and direct transfers. */
    @ParameterizedTest(name = "{0}")
    @EnumSource(PostingStrategyName.class)
    void aMixOfHoldsAndTransfersKeepsEveryInvariant(PostingStrategyName name) throws Exception {
        PostingStrategy strategy = strategy(name);
        HoldService holds = holds(strategy, clock);
        List<Account> wallets = new ArrayList<>(List.of(alice));
        for (int i = 0; i < 4; i++) {
            Account wallet = books.open(AccountType.CUSTOMER_WALLET, "INR");
            books.fund(wallet, 10_000);
            wallets.add(wallet);
        }
        Random random = new Random(7);
        List<Hold> open = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            Account wallet = wallets.get(i % wallets.size());
            open.add(holds.authorize(books.tenant, wallet.id(), inr(1 + random.nextInt(300)), "mix", null));
        }
        List<Callable<Outcome>> tasks = new ArrayList<>();
        for (int i = 0; i < 600; i++) {
            Account from = wallets.get(random.nextInt(wallets.size()));
            Account to = wallets.get((wallets.indexOf(from) + 1 + random.nextInt(wallets.size() - 1)) % wallets.size());
            Hold hold = open.get(random.nextInt(open.size()));
            Account holder = wallets.stream()
                    .filter(w -> w.id().equals(hold.accountId()))
                    .findFirst()
                    .orElseThrow();
            long amount = 1L + random.nextInt(4_000);
            long part = 1L + random.nextInt((int) hold.amount().amount());
            tasks.add(
                    switch (i % 4) {
                        case 0 -> attempt(() -> holds.authorize(books.tenant, from.id(), inr(amount), "mix", null));
                        case 1 -> attempt(() -> holds.capture(hold.id(), books.transfer(holder, chai, part)));
                        case 2 -> attempt(() -> holds.voidHold(books.tenant, hold.id()));
                        default -> attempt(() -> strategy.post(books.transfer(from, to, amount)));
                    });
        }

        List<Outcome> outcomes = Together.run(24, tasks);

        System.out.printf(
                "HOLDS %s: 600 concurrent operations: %s%n",
                name,
                outcomes.stream()
                        .collect(Collectors.groupingBy(o -> o, java.util.TreeMap::new, Collectors.counting())));
        assertThat(outcomes).contains(Outcome.DONE, Outcome.REFUSED, Outcome.ALREADY_RESOLVED);
        long total = balance(chai).ledger().amount();
        for (Account wallet : wallets) {
            assertThat(balance(wallet).available().isNegative()).isFalse();
            total += balance(wallet).ledger().amount();
        }
        assertThat(total).as("money only moved between these accounts").isEqualTo(50_000);
        assertInvariants();
    }

    private static Callable<Outcome> expiry(HoldService holds) {
        return () -> {
            try {
                return Unscoped.call(() -> holds.expireDue(100)) > 0 ? Outcome.DONE : Outcome.ALREADY_RESOLVED;
            } catch (IllegalStateException e) {
                assertThat(e).hasCauseInstanceOf(PostingContentionException.class);
                return Outcome.GAVE_UP;
            }
        };
    }

    private static Callable<Outcome> attempt(Runnable work) {
        return () -> {
            try {
                work.run();
                return Outcome.DONE;
            } catch (InsufficientFundsException e) {
                return Outcome.REFUSED;
            } catch (HoldNotActiveException e) {
                return Outcome.ALREADY_RESOLVED;
            } catch (PostingContentionException e) {
                return Outcome.GAVE_UP;
            }
        };
    }

    private HoldService holds(PostingStrategy strategy, Clock at) {
        return new HoldService(holdStore, accountStore, strategy, events, ids, at);
    }

    private PostingStrategy strategy(PostingStrategyName name) {
        return strategies.stream().filter(s -> s.name() == name).findFirst().orElseThrow();
    }

    private void setHeld(Account account, long held) {
        jdbc.sql("UPDATE account_balance SET held = :held WHERE account_id = :id")
                .param("held", held)
                .param("id", account.id().value())
                .update();
    }

    private AccountBalance balance(Account account) {
        return ledger.account(books.tenant, account.id()).balance();
    }

    private void assertBalance(Account account, long expectedLedger, long expectedHeld) {
        assertThat(balance(account).ledger()).isEqualTo(inr(expectedLedger));
        assertThat(balance(account).held()).isEqualTo(expectedHeld);
        assertThat(balance(account).available()).isEqualTo(inr(expectedLedger - expectedHeld));
    }

    private void assertInvariants() {
        InvariantReport report = verifier.verify(books.tenant);
        assertThat(report.violations().keySet()).containsExactlyInAnyOrderElementsOf(InvariantReport.CHECKS);
        assertThat(report.ok()).as("invariants: %s", report.violations()).isTrue();
    }

    private static Money inr(long amount) {
        return Money.of(amount, "INR");
    }
}
