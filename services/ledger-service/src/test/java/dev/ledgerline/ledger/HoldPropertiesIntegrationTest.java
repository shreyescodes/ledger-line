package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.ledger.HoldScenarios.Model;
import dev.ledgerline.ledger.HoldScenarios.Op;
import dev.ledgerline.ledger.HoldScenarios.Outcome;
import dev.ledgerline.ledger.application.AccountStore;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.HoldStore;
import dev.ledgerline.ledger.application.InvariantReport;
import dev.ledgerline.ledger.application.InvariantVerifier;
import dev.ledgerline.ledger.application.LedgerEvents;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldNotActiveException;
import dev.ledgerline.ledger.domain.InsufficientFundsException;
import dev.ledgerline.ledger.domain.InvalidHoldException;
import dev.ledgerline.ledger.domain.Side;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionType;
import dev.ledgerline.testsupport.property.PropertyCheck;
import dev.ledgerline.testsupport.tenant.WithoutTenant;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Any sequence of postings, holds, captures and voids does exactly what an independent oracle
 * predicts, and leaves every stored invariant intact. Real Postgres, random posting strategy.
 */
@LedgerIntegrationTest
class HoldPropertiesIntegrationTest {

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

    @Test
    @WithoutTenant // every scenario gets its own
    void anySequenceOfHoldsAndPostingsMatchesTheOracle() {
        PropertyCheck.forAll(HoldScenarios::generate)
                .tries(80)
                .shrinkWith(HoldScenarios.shrinker())
                .check(scenario -> TenantScope.run(UUID.randomUUID(), () -> {
                    PostingStrategy strategy = strategies.stream()
                            .filter(candidate -> candidate.name() == scenario.strategy())
                            .findFirst()
                            .orElseThrow();
                    HoldService service = new HoldService(holdStore, accountStore, strategy, events, ids, clock);
                    Books books = new Books(ledger);
                    List<Account> accounts = scenario.accounts().stream()
                            .map(type -> opened(books, type))
                            .toList();
                    Model model = new Model(scenario.accounts());
                    List<Hold> holds = new ArrayList<>();

                    for (Op op : scenario.ops()) {
                        if (holds.isEmpty() && (op instanceof Op.Capture || op instanceof Op.Release)) {
                            continue; // nothing to resolve yet
                        }
                        Outcome actual = outcome(() -> {
                            switch (op) {
                                case Op.Post post ->
                                    strategy.post(move(
                                            books, accounts.get(post.from()), accounts.get(post.to()), post.amount()));
                                case Op.Authorize authorize ->
                                    holds.add(service.authorize(
                                            books.tenant,
                                            accounts.get(authorize.account()).id(),
                                            Money.of(authorize.amount(), "INR"),
                                            null,
                                            null));
                                case Op.Capture capture -> {
                                    Hold hold = holds.get(capture.hold() % holds.size());
                                    Account held = accounts.stream()
                                            .filter(account -> account.id().equals(hold.accountId()))
                                            .findFirst()
                                            .orElseThrow();
                                    service.capture(
                                            hold.id(), move(books, held, accounts.get(capture.to()), capture.amount()));
                                }
                                case Op.Release release ->
                                    service.voidHold(
                                            books.tenant,
                                            holds.get(release.hold() % holds.size())
                                                    .id());
                            }
                        });
                        assertThat(actual).as("outcome of %s", op).isEqualTo(model.apply(op));
                    }

                    for (int i = 0; i < accounts.size(); i++) {
                        AccountBalance balance = ledger.account(
                                        books.tenant, accounts.get(i).id())
                                .balance();
                        assertThat(balance.ledger().amount())
                                .as("ledger balance of account %d", i)
                                .isEqualTo(model.ledger[i]);
                        assertThat(balance.held()).as("held on account %d", i).isEqualTo(model.held(i));
                    }
                    InvariantReport report = verifier.verify(books.tenant);
                    assertThat(report.ok())
                            .as("invariants: %s", report.violations())
                            .isTrue();
                }));
    }

    /** Opens an account of a scenario. */
    Account opened(Books books, AccountType type) {
        return books.open(type, "INR");
    }

    private static Outcome outcome(Runnable work) {
        try {
            work.run();
            return Outcome.DONE;
        } catch (InsufficientFundsException e) {
            return Outcome.INSUFFICIENT_FUNDS;
        } catch (InvalidHoldException e) {
            return Outcome.INVALID_HOLD;
        } catch (HoldNotActiveException e) {
            return Outcome.ALREADY_RESOLVED;
        }
    }

    private static TransactionDraft move(Books books, Account from, Account to, long amount) {
        AccountType type = from.type();
        Side out = HoldScenarios.out(type);
        Money money = Money.of(amount, "INR");
        return new TransactionDraft(
                books.tenant,
                TransactionType.ADJUSTMENT,
                null,
                List.of(new EntryDraft(from.id(), out, money), new EntryDraft(to.id(), out.opposite(), money)));
    }
}
