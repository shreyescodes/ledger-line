package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.application.CollectService;
import dev.ledgerline.payment.application.CollectService.NewCollect;
import dev.ledgerline.payment.application.StoredResponse;
import dev.ledgerline.payment.domain.CollectId;
import dev.ledgerline.payment.domain.CollectRequest;
import dev.ledgerline.payment.domain.PaymentException;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.payment.domain.Vpa;
import dev.ledgerline.security.CurrentTenant;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * A merchant asks a customer for money, and the customer approves or declines (ADR-0034). We only see
 * the tenant's application, so it has to make sure that it is really the customer who decides.
 */
@RestController
@RequestMapping("/v1/collect-requests")
class CollectController {

    private static final int MAX_PAGE = 100;
    private static final long THIRTY_DAYS = 30L * 24 * 60 * 60;

    private final CollectService collects;
    private final WriteRequests writes;
    private final Duration defaultValidity;

    CollectController(
            CollectService collects,
            WriteRequests writes,
            @Value("${payment.collect.validity}") Duration defaultValidity) {
        this.collects = collects;
        this.writes = writes;
        this.defaultValidity = defaultValidity;
    }

    /**
     * A new request.
     *
     * @param payerAddress the customer's payment address, such as {@code alice@acme}
     * @param validForSeconds how long the customer has to decide; leave it out for the usual time
     */
    record AskRequest(
            @NotNull UUID payeeAccountId,
            @NotNull String payerAddress,
            @Positive @Max(ApiTypes.MAX_AMOUNT) long amount,
            @NotNull @Pattern(regexp = ApiTypes.CURRENCY) String currency,
            @Pattern(regexp = ApiTypes.OPAQUE_REF) String reference,
            @Min(60) @Max(THIRTY_DAYS) Long validForSeconds) {}

    record CollectResponse(
            UUID id,
            String status,
            UUID payerAccountId,
            UUID payeeAccountId,
            long amount,
            String currency,
            String reference,
            UUID paymentId,
            Instant createdAt,
            Instant expiresAt,
            Instant updatedAt) {

        static CollectResponse of(CollectRequest request) {
            return new CollectResponse(
                    request.id().value(),
                    request.status().label(),
                    request.payer(),
                    request.payee(),
                    request.amount().amount(),
                    request.amount().currency().code(),
                    request.reference(),
                    request.payment() == null ? null : request.payment().value(),
                    request.createdAt(),
                    request.expiresAt(),
                    request.statusSince());
        }
    }

    record Items<T>(List<T> items) {}

    @PostMapping
    ResponseEntity<byte[]> ask(
            @CurrentTenant UUID tenant, @Valid @RequestBody AskRequest request, HttpServletRequest http) {
        IdempotencyKey key = WriteRequests.key(http);
        NewCollect wanted = new NewCollect(
                request.payeeAccountId(),
                new Vpa(request.payerAddress()),
                Money.of(request.amount(), request.currency()),
                request.reference(),
                request.validForSeconds() == null ? defaultValidity : Duration.ofSeconds(request.validForSeconds()));
        return WriteRequests.respond(collects.ask(
                new TenantId(tenant), key, writes.fingerprint(http, request), wanted, new Responses(http)));
    }

    @GetMapping("/{collectRequestId}")
    CollectResponse request(@CurrentTenant UUID tenant, @PathVariable UUID collectRequestId) {
        return CollectResponse.of(collects.view(new TenantId(tenant), new CollectId(collectRequestId)));
    }

    /** What a customer still has to decide, oldest first. Pass the last id as {@code after} for more. */
    @GetMapping
    Items<CollectResponse> open(
            @CurrentTenant UUID tenant,
            @RequestParam UUID payerAccountId,
            @RequestParam(required = false) UUID after,
            @RequestParam(defaultValue = "50") int limit) {
        CollectId cursor = after == null ? null : new CollectId(after);
        return new Items<>(
                collects.open(new TenantId(tenant), payerAccountId, cursor, Math.clamp(limit, 1, MAX_PAGE)).stream()
                        .map(CollectResponse::of)
                        .toList());
    }

    /** Answers like {@code POST /v1/payments}, because it starts one. */
    @PostMapping("/{collectRequestId}/approve")
    ResponseEntity<byte[]> approve(
            @CurrentTenant UUID tenant, @PathVariable UUID collectRequestId, HttpServletRequest http) {
        return WriteRequests.respond(collects.approve(
                new TenantId(tenant),
                WriteRequests.key(http),
                WriteRequests.fingerprint(http),
                new CollectId(collectRequestId),
                writes.payment(http)));
    }

    /** Needs no idempotency key: declining twice is the same as declining once. */
    @PostMapping("/{collectRequestId}/decline")
    CollectResponse decline(@CurrentTenant UUID tenant, @PathVariable UUID collectRequestId) {
        return CollectResponse.of(collects.decline(new TenantId(tenant), new CollectId(collectRequestId)));
    }

    private final class Responses implements CollectService.Responses {

        private final HttpServletRequest http;

        Responses(HttpServletRequest http) {
            this.http = http;
        }

        @Override
        public StoredResponse of(CollectRequest request) {
            return writes.answer(
                    HttpStatus.CREATED, "/v1/collect-requests/" + request.id(), CollectResponse.of(request));
        }

        @Override
        public StoredResponse of(PaymentException refusal) {
            return writes.refusal(refusal, http);
        }
    }
}
