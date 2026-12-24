package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountCurrencyMismatchException;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldId;
import dev.ledgerline.ledger.domain.HoldNotActiveException;
import dev.ledgerline.ledger.domain.HoldStatus;
import dev.ledgerline.ledger.domain.InsufficientFundsException;
import dev.ledgerline.ledger.domain.InvalidHoldException;
import dev.ledgerline.ledger.domain.PostingPlan;
import dev.ledgerline.ledger.domain.PostingRules;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionId;
import dev.ledgerline.ledger.domain.TransactionType;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** The hold state machine and the capture rules (DOMAIN.md §6), without a database. */
class HoldTest {

    private static final CurrencyCode INR = CurrencyCode.of("INR");
    private static final Instant NOW = Instant.parse("2026-11-02T14:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(3600);

    private final TenantId acme = new TenantId(UUID.randomUUID());
    private final AccountId alice = new AccountId(UUID.randomUUID());
    private final AccountId chai = new AccountId(UUID.randomUUID());
    private final TransactionId tx = new TransactionId(UUID.randomUUID());

    @Test
    void aHoldIsResolvedExactlyOnce() {
        List<UnaryOperator<Hold>> resolutions =
                List.of(h -> h.capture(tx, LATER), h -> h.voided(LATER), h -> h.expire(LATER));

        for (UnaryOperator<Hold> first : resolutions) {
            Hold resolved = first.apply(hold(100, LATER));
            assertThat(resolved.status()).isNotEqualTo(HoldStatus.ACTIVE);
            assertThat(resolved.resolvedAt()).isEqualTo(LATER);
            for (UnaryOperator<Hold> second : resolutions) {
                assertThatThrownBy(() -> second.apply(resolved))
                        .as("resolving a %s hold again", resolved.status())
                        .isInstanceOf(HoldNotActiveException.class);
            }
        }
    }

    @Test
    void aHoldWithoutAnExpiryNeverExpires() {
        Instant muchLater = NOW.plusSeconds(1_000_000_000);

        assertThatThrownBy(() -> hold(100, null).expire(muchLater)).isInstanceOf(InvalidHoldException.class);
        assertThatThrownBy(() -> hold(100, LATER).expire(LATER.minusMillis(1)))
                .as("not due yet")
                .isInstanceOf(InvalidHoldException.class);
    }

    @Test
    void holdsNeedAPositiveAmountAndAFutureExpiry() {
        assertThatThrownBy(() -> hold(0, null)).isInstanceOf(InvalidHoldException.class);
        assertThatThrownBy(() -> hold(100, NOW)).isInstanceOf(InvalidHoldException.class);
    }

    @Test
    void reservingNeedsAvailableMoneyOnEveryAccountType() {
        AccountBalance wallet = balance(alice, AccountType.CUSTOMER_WALLET, -100_000);

        AccountBalance held = wallet.reserve(inr(25_000)); // DOMAIN.md E2.1
        assertThat(held.ledger()).isEqualTo(inr(100_000));
        assertThat(held.available()).isEqualTo(inr(75_000));
        assertThat(held.version()).as("holds create no entries").isEqualTo(wallet.version());
        assertThat(held.release(inr(25_000))).isEqualTo(wallet);
        assertThatThrownBy(() -> held.reserve(inr(75_001))).isInstanceOf(InsufficientFundsException.class);

        // DOMAIN.md E5.X1: a merchant below zero can't refund, although forced debits may debit it.
        AccountBalance merchant = balance(chai, AccountType.MERCHANT, 17_800);
        assertThatThrownBy(() -> merchant.reserve(inr(5_000))).isInstanceOf(InsufficientFundsException.class);
        assertThatThrownBy(() -> wallet.reserve(Money.of(1, "USD")))
                .isInstanceOf(AccountCurrencyMismatchException.class);
    }

    @Test
    void aPostingCanNotSpendHeldMoney() {
        AccountBalance wallet =
                balance(alice, AccountType.CUSTOMER_WALLET, -100).reserve(inr(60));
        Map<AccountId, AccountBalance> balances = Map.of(alice, wallet, chai, balance(chai, AccountType.MERCHANT, 0));

        assertThat(PostingRules.plan(pay(40), balances).newBalances().get(alice).available())
                .isEqualTo(inr(0));
        assertThatThrownBy(() -> PostingRules.plan(pay(41), balances)).isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void aCaptureTakesAtMostTheHoldAndReleasesTheRest() {
        Hold hold = hold(60, null);
        AccountBalance wallet =
                balance(alice, AccountType.CUSTOMER_WALLET, -100).reserve(inr(60));
        Map<AccountId, AccountBalance> balances = Map.of(alice, wallet, chai, balance(chai, AccountType.MERCHANT, 0));

        PostingPlan partial = PostingRules.planCapture(hold, pay(45), balances);
        assertThat(partial.newBalances().get(alice).ledger()).isEqualTo(inr(55));
        assertThat(partial.newBalances().get(alice).held()).isZero();

        assertThatThrownBy(() -> PostingRules.planCapture(hold, pay(61), balances))
                .as("more than was held, although the wallet has it")
                .isInstanceOf(InvalidHoldException.class);
        TransactionDraft wrongWay = draft(EntryDraft.credit(alice, inr(10)), EntryDraft.debit(chai, inr(10)));
        assertThatThrownBy(() -> PostingRules.planCapture(hold, wrongWay, balances))
                .as("pays the holder instead of debiting them")
                .isInstanceOf(InvalidHoldException.class);
        TransactionDraft elsewhere = draft(EntryDraft.credit(chai, inr(10)), EntryDraft.debit(chai, inr(10)));
        assertThatThrownBy(() -> PostingRules.planCapture(hold, elsewhere, balances))
                .as("doesn't touch the held account")
                .isInstanceOf(InvalidHoldException.class);
        assertThatThrownBy(() -> PostingRules.planCapture(hold.voided(LATER), pay(45), balances))
                .isInstanceOf(HoldNotActiveException.class);
    }

    private TransactionDraft pay(long amount) {
        return draft(EntryDraft.debit(alice, inr(amount)), EntryDraft.credit(chai, inr(amount)));
    }

    private TransactionDraft draft(EntryDraft... entries) {
        return new TransactionDraft(acme, TransactionType.PAYMENT, null, List.of(entries));
    }

    private Hold hold(long amount, Instant expiresAt) {
        return Hold.active(new HoldId(UUID.randomUUID()), acme, alice, inr(amount), "pay_1", NOW, expiresAt);
    }

    private AccountBalance balance(AccountId id, AccountType type, long raw) {
        return new AccountBalance(id, acme, type, INR, raw, 0, 1);
    }

    private static Money inr(long amount) {
        return Money.of(amount, INR);
    }
}
