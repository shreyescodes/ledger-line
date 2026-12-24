package dev.ledgerline.payment;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.Ledger;
import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.Posting;
import dev.ledgerline.payment.domain.SystemAccount;
import dev.ledgerline.payment.domain.TenantId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Keeps books in memory by the ledger's rules: balances, holds, idempotency keys and stored
 * refusals. One chosen call can go wrong, before or after it did its work.
 */
final class FakeLedger implements Ledger {

    enum Fault {
        /** Not done, and we are told to try again. */
        UNAVAILABLE,
        /** Done, but the answer got lost. */
        ANSWER_LOST,
        /** Our process dies before the call. */
        CRASH_BEFORE,
        /** Our process dies after the call, before it can save the result. */
        CRASH_AFTER
    }

    private record Account(TenantId tenant, AccountKind kind, SystemAccount system, CurrencyCode currency) {}

    private record Hold(UUID account, long amount, String status) {}

    private final Map<UUID, Account> accounts = new HashMap<>();
    /** Credits minus debits: what the tenant owes the holder. */
    private final Map<UUID, Long> balances = new HashMap<>();

    private final Map<UUID, Hold> holds = new HashMap<>();
    private final Map<String, Supplier<UUID>> answers = new HashMap<>();
    private final List<Posting> postings = new ArrayList<>();
    private int callsUntilFault = -1;
    private Fault fault;
    private Runnable afterFault = () -> {};
    private int faults;

    synchronized UUID open(TenantId tenant, AccountKind kind, String currency, long balance) {
        UUID id = UUID.randomUUID();
        accounts.put(id, new Account(tenant, kind, null, CurrencyCode.of(currency)));
        balances.put(id, balance);
        return id;
    }

    /** The call after {@code calls} more calls goes wrong, once. */
    synchronized void failAfter(int calls, Fault how) {
        failAfter(calls, how, () -> {});
    }

    /** The same, and then something else changes before anybody can try again. */
    synchronized void failAfter(int calls, Fault how, Runnable then) {
        callsUntilFault = calls;
        fault = how;
        afterFault = then;
    }

    /** From now on the account is of another kind. */
    synchronized void turnInto(UUID account, AccountKind kind) {
        accounts.computeIfPresent(account, (_, old) -> new Account(old.tenant(), kind, null, old.currency()));
    }

    synchronized void clearFault() {
        callsUntilFault = -1;
        faults = 0;
    }

    /** How many faults have happened since the last {@link #clearFault}. */
    synchronized int faults() {
        return faults;
    }

    synchronized long balance(UUID account) {
        return balances.get(account);
    }

    synchronized long balance(TenantId tenant, SystemAccount type) {
        return accounts.entrySet().stream()
                .filter(entry -> entry.getValue().tenant().equals(tenant)
                        && entry.getValue().system() == type)
                .mapToLong(entry -> balances.get(entry.getKey()))
                .sum();
    }

    synchronized long held(UUID account) {
        return holds.values().stream()
                .filter(hold -> hold.account().equals(account) && hold.status().equals("ACTIVE"))
                .mapToLong(Hold::amount)
                .sum();
    }

    synchronized List<Posting> postings(String reference) {
        return postings.stream()
                .filter(posting -> posting.reference().equals(reference))
                .toList();
    }

    /** As if a person had released the hold by hand. */
    synchronized void release(UUID hold) {
        holds.computeIfPresent(hold, (_, held) -> new Hold(held.account(), held.amount(), "VOIDED"));
    }

    @Override
    public synchronized AccountInfo account(TenantId tenant, UUID account) {
        return withFault(() -> {
            Account found = accounts.get(account);
            if (found == null || !found.tenant().equals(tenant)) {
                throw new Refused("unknown-account", "no account " + account);
            }
            return new AccountInfo(found.kind(), found.currency());
        });
    }

    @Override
    public synchronized UUID systemAccount(TenantId tenant, SystemAccount type, CurrencyCode currency) {
        return withFault(() -> accounts.entrySet().stream()
                .filter(entry -> entry.getValue().equals(new Account(tenant, AccountKind.SYSTEM, type, currency)))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseGet(() -> {
                    UUID id = UUID.randomUUID();
                    accounts.put(id, new Account(tenant, AccountKind.SYSTEM, type, currency));
                    balances.put(id, 0L);
                    return id;
                }));
    }

    @Override
    public synchronized UUID hold(TenantId tenant, IdempotencyKey key, UUID account, Money amount, String reference) {
        return withFault(() -> once(key, () -> {
            if (balances.get(account) - held(account) < amount.amount()) {
                throw new Refused("insufficient-funds", "not enough in " + account);
            }
            UUID id = UUID.randomUUID();
            holds.put(id, new Hold(account, amount.amount(), "ACTIVE"));
            return id;
        }));
    }

    @Override
    public synchronized UUID capture(TenantId tenant, IdempotencyKey key, UUID hold, Posting posting) {
        return withFault(() -> once(key, () -> {
            resolve(hold, "CAPTURED");
            return book(posting);
        }));
    }

    @Override
    public synchronized void voidHold(TenantId tenant, IdempotencyKey key, UUID hold) {
        withFault(() -> once(key, () -> {
            resolve(hold, "VOIDED");
            return hold;
        }));
    }

    @Override
    public synchronized UUID post(TenantId tenant, IdempotencyKey key, Posting posting) {
        return withFault(() -> once(key, () -> book(posting)));
    }

    private void resolve(UUID hold, String status) {
        Hold held = holds.get(hold);
        if (!held.status().equals("ACTIVE")) {
            throw new Refused("hold-not-active", "hold " + hold + " is " + held.status());
        }
        holds.put(hold, new Hold(held.account(), held.amount(), status));
    }

    private UUID book(Posting posting) {
        long sum = 0;
        for (Posting.Line line : posting.lines()) {
            long signed = line.side() == Posting.Side.CREDIT
                    ? line.amount().amount()
                    : -line.amount().amount();
            sum += signed;
            balances.merge(line.account(), signed, Long::sum);
        }
        if (sum != 0) {
            throw new AssertionError("unbalanced: " + posting);
        }
        postings.add(posting);
        return UUID.randomUUID();
    }

    /** The same key gives the same answer, and refusals are answers too. */
    private UUID once(IdempotencyKey key, Supplier<UUID> work) {
        Supplier<UUID> known = answers.get(key.value());
        if (known == null) {
            try {
                UUID result = work.get();
                known = () -> result;
            } catch (Refused e) {
                known = () -> {
                    throw e;
                };
            }
            answers.put(key.value(), known);
        }
        return known.get();
    }

    private <T> T withFault(Supplier<T> call) {
        boolean now = callsUntilFault == 0;
        if (callsUntilFault >= 0) {
            callsUntilFault--;
        }
        if (!now) {
            return call.get();
        }
        faults++;
        if (fault == Fault.ANSWER_LOST || fault == Fault.CRASH_AFTER) {
            var _ = call.get();
        }
        afterFault.run();
        throw switch (fault) {
            case UNAVAILABLE -> new Unavailable("simulated outage", null);
            case ANSWER_LOST -> new Unavailable("simulated lost answer", null);
            case CRASH_BEFORE -> new IllegalStateException("simulated crash before the call");
            case CRASH_AFTER -> new IllegalStateException("simulated crash after the call");
        };
    }
}
