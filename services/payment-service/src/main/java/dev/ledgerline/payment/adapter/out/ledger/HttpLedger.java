package dev.ledgerline.payment.adapter.out.ledger;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.Ledger;
import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.Posting;
import dev.ledgerline.payment.domain.SystemAccount;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.security.Caller;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;
import org.springframework.web.client.RestClientException;

/** ledger-service over HTTP. */
public final class HttpLedger implements Ledger {

    private static final Logger LOG = LoggerFactory.getLogger(HttpLedger.class);
    private static final String PROBLEM = "urn:ledgerline:problem:";
    /** Problems that say "not now" and not "no". */
    private static final Set<String> TEMPORARY = Set.of("posting-contention", "idempotency-key-in-use");
    /** Refusals of our access. They say nothing about the payment, which must not fail because of them. */
    private static final Set<Integer> NO_ACCESS = Set.of(401, 403, 429);

    private final RestClient http;
    /** The tenant's own accounts never change, so each is looked up once. */
    private final ConcurrentMap<SystemAccountKey, UUID> systemAccounts = new ConcurrentHashMap<>();

    public HttpLedger(RestClient http) {
        this.http = http;
    }

    private record SystemAccountKey(TenantId tenant, SystemAccount type, CurrencyCode currency) {}

    private record Account(UUID id, String type, String currency) {}

    private record Hold(UUID id) {}

    private record Transaction(UUID id) {}

    private record Capture(Transaction transaction) {}

    private record Problem(String type, String detail) {}

    private record HoldRequest(UUID accountId, long amount, String currency, String reference) {}

    private record EntryRequest(UUID accountId, Posting.Side side, long amount, String currency) {}

    private record PostRequest(String type, String reference, List<EntryRequest> entries) {

        static PostRequest of(Posting posting) {
            return new PostRequest(
                    posting.type(),
                    posting.reference(),
                    posting.lines().stream()
                            .map(line -> new EntryRequest(
                                    line.account(),
                                    line.side(),
                                    line.amount().amount(),
                                    line.amount().currency().code()))
                            .toList());
        }
    }

    @Override
    public AccountInfo account(TenantId tenant, UUID account) {
        Account found = call(HttpMethod.GET, "/v1/accounts/{account}", tenant, null, null, Account.class, account);
        AccountKind kind = switch (found.type()) {
            case "CUSTOMER_WALLET" -> AccountKind.CUSTOMER_WALLET;
            case "MERCHANT" -> AccountKind.MERCHANT;
            default -> AccountKind.SYSTEM;
        };
        return new AccountInfo(kind, CurrencyCode.of(found.currency()));
    }

    @Override
    public UUID systemAccount(TenantId tenant, SystemAccount type, CurrencyCode currency) {
        SystemAccountKey key = new SystemAccountKey(tenant, type, currency);
        UUID known = systemAccounts.get(key);
        if (known == null) {
            // Not computeIfAbsent, which would hold a lock during the call. Asking twice is harmless.
            String path = "/v1/system-accounts/{type}/{currency}";
            known = call(HttpMethod.PUT, path, tenant, null, null, Account.class, type, currency)
                    .id();
            systemAccounts.put(key, known);
        }
        return known;
    }

    @Override
    public UUID hold(TenantId tenant, IdempotencyKey key, UUID account, Money amount, String reference) {
        HoldRequest request =
                new HoldRequest(account, amount.amount(), amount.currency().code(), reference);
        return call(HttpMethod.POST, "/v1/holds", tenant, key, request, Hold.class)
                .id();
    }

    @Override
    public UUID capture(TenantId tenant, IdempotencyKey key, UUID hold, Posting posting) {
        String path = "/v1/holds/{hold}/capture";
        return call(HttpMethod.POST, path, tenant, key, PostRequest.of(posting), Capture.class, hold)
                .transaction()
                .id();
    }

    @Override
    public void voidHold(TenantId tenant, IdempotencyKey key, UUID hold) {
        call(HttpMethod.POST, "/v1/holds/{hold}/void", tenant, key, null, Hold.class, hold);
    }

    @Override
    public UUID post(TenantId tenant, IdempotencyKey key, Posting posting) {
        return call(HttpMethod.POST, "/v1/transactions", tenant, key, PostRequest.of(posting), Transaction.class)
                .id();
    }

    /**
     * Calls the ledger.
     *
     * @param path a template. Calls are measured by path, and every account would be another one
     */
    private <T> T call(
            HttpMethod method,
            String path,
            TenantId tenant,
            IdempotencyKey key,
            Object body,
            Class<T> answer,
            Object... variables) {
        RestClient.RequestBodySpec request =
                http.method(method).uri(path, variables).header(Caller.TENANT_HEADER, tenant.toString());
        if (key != null) {
            request.header(IdempotencyKey.HEADER, key.value());
        }
        if (body != null) {
            request.body(body);
        }
        try {
            return request.exchange((_, response) -> read(method + " " + path, response, answer));
        } catch (RestClientException e) {
            throw new Unavailable("no usable answer from the ledger to " + method + " " + path, e);
        }
    }

    private static <T> T read(String what, ConvertibleClientHttpResponse response, Class<T> type) throws IOException {
        int status = response.getStatusCode().value();
        if (status / 100 == 2) {
            T answer = response.bodyTo(type);
            if (answer == null) {
                throw new Unavailable("the ledger answered " + what + " with nothing", null);
            }
            return answer;
        }
        if (NO_ACCESS.contains(status)) {
            LOG.warn("The ledger refused us access to {} with status {}", what, status);
        } else if (status < 500) {
            Problem problem = response.bodyTo(Problem.class);
            // Only the ledger's own refusals count. A 404 from a wrong address must not fail payments.
            if (problem != null && problem.type() != null && problem.type().startsWith(PROBLEM)) {
                String code = problem.type().substring(PROBLEM.length());
                if (!TEMPORARY.contains(code)) {
                    throw new Refused(code, problem.detail());
                }
            } else {
                LOG.warn("Unexpected answer {} from the ledger to {}", status, what);
            }
        }
        throw new Unavailable("the ledger answered " + what + " with status " + status, null);
    }
}
