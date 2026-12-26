package dev.ledgerline.reconciliation;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.application.Ledger;
import dev.ledgerline.reconciliation.application.Unavailable;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.LedgerTransaction;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.Side;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Keeps books in memory: balances, idempotency keys, and wallets that can't go below zero. */
final class FakeLedger implements Ledger {

    record Leg(UUID account, Side side, long amount) {

        static Leg debit(UUID account, long amount) {
            return new Leg(account, Side.DEBIT, amount);
        }

        static Leg credit(UUID account, long amount) {
            return new Leg(account, Side.CREDIT, amount);
        }
    }

    private record Account(TenantId tenant, String type, String currency) {}

    private record Recorded(TenantId tenant, LedgerTransaction transaction) {}

    private final Clock clock;
    private final Faults faults;
    private final Map<UUID, Account> accounts = new HashMap<>();
    /** Debits minus credits. */
    private final Map<UUID, Long> balances = new HashMap<>();

    private final Map<String, UUID> answers = new HashMap<>();
    private final List<Recorded> transactions = new ArrayList<>();
    private boolean closed;
    /** When postings are recorded; null for the clock's time. */
    private Instant postingTime;

    FakeLedger(Clock clock, Faults faults) {
        this.clock = clock;
        this.faults = faults;
    }

    synchronized UUID open(TenantId tenant, String type, String currency) {
        UUID id = UUID.randomUUID();
        accounts.put(id, new Account(tenant, type, currency));
        balances.put(id, 0L);
        return id;
    }

    /** One of the tenant's own accounts. */
    synchronized UUID own(TenantId tenant, String type, String currency) {
        Account wanted = new Account(tenant, type, currency);
        return accounts.entrySet().stream()
                .filter(entry -> entry.getValue().equals(wanted))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseGet(() -> open(tenant, type, currency));
    }

    /** While it is closed nobody gets an answer. */
    synchronized void close(boolean now) {
        closed = now;
    }

    /** Records postings on this day, until it is null again. The clock stands still in these tests. */
    synchronized void postOn(LocalDate day) {
        postingTime = day == null ? null : Company.noon(day);
    }

    /** Debits minus credits. */
    synchronized long balance(UUID account) {
        return balances.get(account);
    }

    synchronized List<LedgerTransaction> transactions(TenantId tenant) {
        return transactions.stream()
                .filter(one -> one.tenant().equals(tenant))
                .map(Recorded::transaction)
                .toList();
    }

    /** What somebody else posts. */
    synchronized UUID record(TenantId tenant, String type, String reference, Instant at, Leg... legs) {
        return book(tenant, type, reference, at, Arrays.asList(legs));
    }

    private UUID book(TenantId tenant, String type, String reference, Instant at, List<Leg> legs) {
        Map<String, Long> sums = new HashMap<>();
        for (Leg leg : legs) {
            Account account = accounts.get(leg.account());
            if (account == null || !account.tenant().equals(tenant)) {
                throw new Refused("unknown-account", "no account " + leg.account());
            }
            long signed = signed(leg);
            sums.merge(account.currency(), signed, Long::sum);
            if (account.type().equals("CUSTOMER_WALLET") && balances.get(leg.account()) + signed > 0) {
                throw new Refused("insufficient-funds", "not enough in " + leg.account());
            }
        }
        if (sums.values().stream().anyMatch(sum -> sum != 0)) {
            throw new Refused("invalid-transaction", "unbalanced: " + legs);
        }
        legs.forEach(leg -> balances.merge(leg.account(), signed(leg), Long::sum));
        UUID id = UUID.randomUUID();
        List<LedgerTransaction.Entry> entries = legs.stream()
                .map(leg -> new LedgerTransaction.Entry(
                        accounts.get(leg.account()).type(),
                        leg.side(),
                        Money.of(leg.amount(), accounts.get(leg.account()).currency())))
                .toList();
        transactions.add(new Recorded(tenant, new LedgerTransaction(id, type, reference, at, entries)));
        return id;
    }

    private static long signed(Leg leg) {
        return leg.side() == Side.DEBIT ? leg.amount() : -leg.amount();
    }

    @Override
    public synchronized List<LedgerTransaction> recorded(TenantId tenant, LocalDate day, UUID after, int limit) {
        return faults.around("ledger.recorded", () -> {
            List<LedgerTransaction> all = whileOpen(tenant).stream()
                    .filter(one -> LocalDate.ofInstant(one.recordedAt(), ZoneOffset.UTC)
                            .equals(day))
                    .sorted(Comparator.comparing(LedgerTransaction::recordedAt)
                            .thenComparing(one -> one.id().toString()))
                    .toList();
            int start = after == null
                    ? 0
                    : 1 + all.stream().map(LedgerTransaction::id).toList().indexOf(after);
            return all.stream().skip(start).limit(limit).toList();
        });
    }

    @Override
    public synchronized List<LedgerTransaction> withReference(TenantId tenant, String reference) {
        return faults.around(
                "ledger.withReference",
                () -> whileOpen(tenant).stream()
                        .filter(one -> reference.equals(one.reference()))
                        .toList());
    }

    @Override
    public synchronized String accountType(TenantId tenant, UUID account) {
        return faults.around("ledger.accountType", () -> {
            var _ = whileOpen(tenant);
            Account found = accounts.get(account);
            if (found == null || !found.tenant().equals(tenant)) {
                throw new Refused("unknown-account", "no account " + account);
            }
            return found.type();
        });
    }

    @Override
    public synchronized UUID post(Posting posting) {
        return faults.around("ledger.post", () -> {
            var _ = whileOpen(posting.tenant());
            String key = posting.tenant() + " " + posting.reference();
            UUID known = answers.get(key);
            if (known == null) {
                known = book(
                        posting.tenant(),
                        posting.purpose().ledgerType(),
                        posting.reference(),
                        postingTime == null ? clock.instant() : postingTime,
                        posting.entries().stream()
                                .map(entry -> new Leg(
                                        account(posting.tenant(), entry),
                                        entry.side(),
                                        entry.amount().amount()))
                                .toList());
                answers.put(key, known);
            }
            return known;
        });
    }

    /** As if the ledger's idempotency keys had expired. */
    synchronized void forgetKeys() {
        answers.clear();
    }

    private UUID account(TenantId tenant, Posting.Entry entry) {
        return switch (entry.account()) {
            case AccountRef.ById(UUID id) -> id;
            case AccountRef.Own own ->
                own(tenant, own.type().name(), entry.amount().currency().code());
        };
    }

    private List<LedgerTransaction> whileOpen(TenantId tenant) {
        if (closed) {
            throw new Unavailable("the ledger is closed", null);
        }
        return transactions(tenant);
    }
}
