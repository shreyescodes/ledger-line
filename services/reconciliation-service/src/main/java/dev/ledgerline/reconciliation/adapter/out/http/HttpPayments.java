package dev.ledgerline.reconciliation.adapter.out.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.adapter.out.http.ServiceClient.ProblemException;
import dev.ledgerline.reconciliation.application.Payments;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.http.HttpMethod;
import org.springframework.web.client.RestClient;

/** payment-service over HTTP. */
public final class HttpPayments implements Payments {

    private final ServiceClient http;

    public HttpPayments(RestClient http) {
        this.http = new ServiceClient("payment-service", http);
    }

    private record Payment(UUID id, String status, UUID ledgerTransactionId) {

        Standing toStanding() {
            return new Standing(id, status(status), ledgerTransactionId);
        }

        private static Status status(String state) {
            return switch (state) {
                case "COMPLETED" -> Status.COMPLETED;
                case "FAILED", "COMPENSATING", "COMPENSATED" -> Status.FAILED;
                case "PSP_UNKNOWN" -> Status.UNKNOWN;
                default -> Status.IN_PROGRESS;
            };
        }
    }

    private record PaymentList(List<Payment> items) {}

    private record UnresolvedList(List<Unresolved> items) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record Finding(String finding, String pspRef, Long amount, String currency) {}

    @Override
    public Optional<Standing> find(TenantId tenant, UUID payment) {
        return ifKnown(() -> http.get(tenant, Payment.class, "/v1/payments/{payment}", payment));
    }

    @Override
    public List<Standing> withPspRef(TenantId tenant, String pspRef) {
        return http.get(tenant, PaymentList.class, "/v1/payments?pspRef={pspRef}", pspRef).items().stream()
                .map(Payment::toStanding)
                .toList();
    }

    @Override
    public Optional<Standing> settled(TenantId tenant, UUID payment, String pspRef, Money amount) {
        return tell(
                tenant,
                payment,
                new Finding(
                        "SETTLED", pspRef, amount.amount(), amount.currency().code()));
    }

    @Override
    public Optional<Standing> notYet(TenantId tenant, UUID payment) {
        return tell(tenant, payment, new Finding("NOT_YET", null, null, null));
    }

    @Override
    public Optional<Standing> never(TenantId tenant, UUID payment) {
        return tell(tenant, payment, new Finding("NEVER", null, null, null));
    }

    @Override
    public List<Unresolved> unresolved(TenantId tenant, UUID after, int limit) {
        String path = "/v1/payments/unresolved?limit={limit}";
        UnresolvedList page = after == null
                ? http.get(tenant, UnresolvedList.class, path, limit)
                : http.get(tenant, UnresolvedList.class, path + "&after={after}", limit, after);
        return page.items();
    }

    /** A PUT that says the same again changes nothing, so it needs no idempotency key. */
    private Optional<Standing> tell(TenantId tenant, UUID payment, Finding finding) {
        return ifKnown(() -> http.send(
                HttpMethod.PUT, tenant, null, finding, Payment.class, "/v1/payments/{payment}/settlement", payment));
    }

    private static Optional<Standing> ifKnown(Supplier<Payment> call) {
        try {
            return Optional.of(call.get().toStanding());
        } catch (ProblemException e) {
            if (e.code().equals("unknown-payment")) {
                return Optional.empty();
            }
            throw e;
        }
    }
}
