package dev.ledgerline.reconciliation.adapter.out.http;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.adapter.out.http.ServiceClient.ProblemException;
import dev.ledgerline.reconciliation.application.Ledger;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.LedgerTransaction;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.Side;
import dev.ledgerline.reconciliation.domain.SystemAccount;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;

/** ledger-service over HTTP. */
public final class HttpLedger implements Ledger {

    private final ServiceClient http;
    /** The tenant's own accounts never change, so each is looked up once. */
    private final ConcurrentMap<OwnAccount, UUID> ownAccounts = new ConcurrentHashMap<>();

    public HttpLedger(RestClient http) {
        this.http = new ServiceClient("the ledger", http);
    }

    private record OwnAccount(TenantId tenant, SystemAccount type, CurrencyCode currency) {}

    private record Account(UUID id, String type) {}

    private record Transaction(UUID id) {}

    private record Transactions(List<Item> items) {

        private record Item(UUID id, String type, String reference, Instant recordedAt, List<Entry> entries) {}

        private record Entry(String accountType, Side side, long amount, String currency) {}

        List<LedgerTransaction> toDomain() {
            return items.stream()
                    .map(item -> new LedgerTransaction(
                            item.id(),
                            item.type(),
                            item.reference(),
                            item.recordedAt(),
                            item.entries().stream()
                                    .map(entry -> new LedgerTransaction.Entry(
                                            entry.accountType(),
                                            entry.side(),
                                            Money.of(entry.amount(), entry.currency())))
                                    .toList()))
                    .toList();
        }
    }

    private record EntryRequest(UUID accountId, Side side, long amount, String currency) {}

    private record PostRequest(String type, String reference, List<EntryRequest> entries) {}

    @Override
    public List<LedgerTransaction> recorded(TenantId tenant, LocalDate day, UUID after, int limit) {
        Instant from = day.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant before = day.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        String path = "/v1/transactions?recordedFrom={from}&recordedBefore={before}&limit={limit}";
        Transactions page = after == null
                ? http.get(tenant, Transactions.class, path, from, before, limit)
                : http.get(tenant, Transactions.class, path + "&after={after}", from, before, limit, after);
        return page.toDomain();
    }

    @Override
    public List<LedgerTransaction> withReference(TenantId tenant, String reference) {
        return http.get(tenant, Transactions.class, "/v1/transactions?reference={reference}", reference)
                .toDomain();
    }

    @Override
    public String accountType(TenantId tenant, UUID account) {
        try {
            return http.get(tenant, Account.class, "/v1/accounts/{account}", account)
                    .type();
        } catch (ProblemException e) {
            throw new Refused(e.code(), e.getMessage());
        }
    }

    @Override
    public UUID post(Posting posting) {
        List<EntryRequest> entries = posting.entries().stream()
                .map(entry -> new EntryRequest(
                        id(posting.tenant(), entry.account(), entry.amount().currency()),
                        entry.side(),
                        entry.amount().amount(),
                        entry.amount().currency().code()))
                .toList();
        try {
            return http.send(
                            HttpMethod.POST,
                            posting.tenant(),
                            new IdempotencyKey(posting.reference()),
                            new PostRequest(posting.purpose().ledgerType(), posting.reference(), entries),
                            Transaction.class,
                            "/v1/transactions")
                    .id();
        } catch (ProblemException e) {
            throw new Refused(e.code(), e.getMessage());
        }
    }

    private UUID id(TenantId tenant, AccountRef account, CurrencyCode currency) {
        return switch (account) {
            case AccountRef.ById(UUID id) -> id;
            case AccountRef.Own(SystemAccount type) -> ownAccount(new OwnAccount(tenant, type, currency));
        };
    }

    private UUID ownAccount(OwnAccount wanted) {
        UUID known = ownAccounts.get(wanted);
        if (known == null) {
            // Not computeIfAbsent, which would hold a lock during the call. Asking twice is harmless.
            known = http.send(
                            HttpMethod.PUT,
                            wanted.tenant(),
                            null,
                            null,
                            Account.class,
                            "/v1/system-accounts/{type}/{currency}",
                            wanted.type(),
                            wanted.currency())
                    .id();
            ownAccounts.put(wanted, known);
        }
        return known;
    }
}
