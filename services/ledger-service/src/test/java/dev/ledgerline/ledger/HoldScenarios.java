package dev.ledgerline.ledger;

import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.Side;
import dev.ledgerline.testsupport.property.PropertyCheck;
import dev.ledgerline.testsupport.property.Shrinkers;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/**
 * Random sequences of postings and hold operations on a few INR accounts. Amounts are small and
 * close together, so refusals, over-captures and double resolutions come up all the time.
 */
final class HoldScenarios {

    private static final List<PostingStrategyName> STRATEGIES = List.of(PostingStrategyName.values());
    /** Credit-normal and debit-normal, with and without the non-negative flag. */
    private static final List<AccountType> TYPES =
            List.of(AccountType.CUSTOMER_WALLET, AccountType.MERCHANT, AccountType.SUSPENSE);

    private HoldScenarios() {}

    sealed interface Op {
        /** Moves {@code amount} out of one account; the other gets the opposite entry. */
        record Post(int from, int to, long amount) implements Op {}

        record Authorize(int account, long amount) implements Op {}

        /** {@code hold} counts authorized holds, modulo how many there are. */
        record Capture(int hold, int to, long amount) implements Op {}

        record Release(int hold) implements Op {}
    }

    record Scenario(PostingStrategyName strategy, List<AccountType> accounts, List<Op> ops) {
        Scenario {
            accounts = List.copyOf(accounts);
            ops = List.copyOf(ops);
        }
    }

    enum Outcome {
        DONE,
        INSUFFICIENT_FUNDS,
        INVALID_HOLD,
        ALREADY_RESOLVED
    }

    static Scenario generate(SplittableRandom random) {
        List<AccountType> accounts = new ArrayList<>(List.of(AccountType.PSP_CLEARING, AccountType.CUSTOMER_WALLET));
        for (int extra = random.nextInt(1, 4); extra > 0; extra--) {
            AccountType type = TYPES.get(random.nextInt(TYPES.size()));
            // A tenant has only one of each system account.
            accounts.add(type.system() && accounts.contains(type) ? AccountType.MERCHANT : type);
        }
        List<Op> ops = new ArrayList<>();
        // Start with money in the wallet, or nearly everything would be refused.
        ops.add(new Op.Post(0, 1, 2_000));
        for (int count = random.nextInt(1, 40); count > 0; count--) {
            int account = random.nextInt(accounts.size());
            int other = (account + 1 + random.nextInt(accounts.size() - 1)) % accounts.size();
            long amount = random.nextLong(1, 1_001);
            ops.add(
                    switch (random.nextInt(4)) {
                        case 0 -> new Op.Post(account, other, amount);
                        case 1 -> new Op.Authorize(account, amount);
                        case 2 -> new Op.Capture(random.nextInt(100), other, amount);
                        default -> new Op.Release(random.nextInt(100));
                    });
        }
        return new Scenario(STRATEGIES.get(random.nextInt(STRATEGIES.size())), accounts, ops);
    }

    static PropertyCheck.Shrinker<Scenario> shrinker() {
        PropertyCheck.Shrinker<List<Op>> ops = Shrinkers.list();
        return scenario -> ops.candidates(scenario.ops())
                .map(fewer -> new Scenario(scenario.strategy(), scenario.accounts(), fewer));
    }

    /** The side that takes value out of an account. */
    static Side out(AccountType type) {
        return type.category().normalSide().opposite();
    }

    /**
     * An independent oracle, written without the domain classes it checks: ledger balances in each
     * account's normal direction, and a plain list of holds that held balances are summed from.
     */
    static final class Model {

        static final class ModelHold {
            final int account;
            final long amount;
            boolean active = true;

            ModelHold(int account, long amount) {
                this.account = account;
                this.amount = amount;
            }
        }

        private final List<AccountType> types;
        final List<ModelHold> holds = new ArrayList<>();
        long[] ledger;

        Model(List<AccountType> types) {
            this.types = types;
            this.ledger = new long[types.size()];
        }

        long held(int account) {
            return holds.stream()
                    .filter(hold -> hold.active && hold.account == account)
                    .mapToLong(hold -> hold.amount)
                    .sum();
        }

        Outcome apply(Op op) {
            return switch (op) {
                case Op.Post post -> move(post.from(), post.to(), post.amount());
                case Op.Authorize authorize -> {
                    int account = authorize.account();
                    if (ledger[account] - held(account) < authorize.amount()) {
                        yield Outcome.INSUFFICIENT_FUNDS;
                    }
                    holds.add(new ModelHold(account, authorize.amount()));
                    yield Outcome.DONE;
                }
                case Op.Capture capture -> {
                    ModelHold hold = holds.get(capture.hold() % holds.size());
                    if (!hold.active) {
                        yield Outcome.ALREADY_RESOLVED;
                    }
                    // Paying the held account itself takes nothing out of it: that is no capture.
                    if (capture.amount() > hold.amount || capture.to() == hold.account) {
                        yield Outcome.INVALID_HOLD;
                    }
                    hold.active = false;
                    Outcome outcome = move(hold.account, capture.to(), capture.amount());
                    hold.active = outcome != Outcome.DONE;
                    yield outcome;
                }
                case Op.Release release -> {
                    ModelHold hold = holds.get(release.hold() % holds.size());
                    if (!hold.active) {
                        yield Outcome.ALREADY_RESOLVED;
                    }
                    hold.active = false;
                    yield Outcome.DONE;
                }
            };
        }

        private Outcome move(int from, int to, long amount) {
            long[] next = ledger.clone();
            next[from] -= amount;
            // The other entry is on the opposite side, which increases an account whose normal side
            // matches the payer's and decreases one whose normal side is the other one.
            next[to] += out(types.get(from)) == out(types.get(to)) ? amount : -amount;
            for (int account : new int[] {from, to}) {
                if (types.get(account).nonNegative() && next[account] - held(account) < 0) {
                    return Outcome.INSUFFICIENT_FUNDS;
                }
            }
            ledger = next;
            return Outcome.DONE;
        }
    }
}
