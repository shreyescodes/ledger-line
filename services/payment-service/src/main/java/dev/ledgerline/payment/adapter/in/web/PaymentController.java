package dev.ledgerline.payment.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.CreatePaymentRequest;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.PaymentDetails;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.PaymentResponse;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.RefundRequest;
import dev.ledgerline.payment.application.PaymentService;
import dev.ledgerline.payment.application.PaymentService.NewPayment;
import dev.ledgerline.payment.application.PaymentService.Reply;
import dev.ledgerline.payment.application.StoredResponse;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentException;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The public payment API. A write answers 201 when the payment is finished, successfully or not,
 * and 202 while it isn't: see {@code status}, and follow {@code Location} for news.
 */
@RestController
@RequestMapping("/v1/payments")
class PaymentController {

    // Until Stage 7 brings API keys, the caller names its tenant.
    private static final String TENANT_HEADER = "X-Tenant-Id";
    private static final String REPLAYED_HEADER = "Idempotency-Replayed";

    private final PaymentService payments;
    private final JsonMapper json;
    private final JsonMapper canonical;

    PaymentController(PaymentService payments, JsonMapper json) {
        this.payments = payments;
        this.json = json.rebuild()
                .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
                .build();
        // For fingerprints. Hashing the parsed body makes whitespace and field order irrelevant, and
        // leaving nulls out keeps old hashes valid when an optional field is added.
        this.canonical = json.rebuild()
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
    }

    @PostMapping
    ResponseEntity<byte[]> create(
            @RequestHeader(TENANT_HEADER) UUID tenant,
            @Valid @RequestBody CreatePaymentRequest request,
            HttpServletRequest http) {
        IdempotencyKey key = key(http);
        NewPayment payment = request.toNewPayment();
        return respond(payments.create(
                new TenantId(tenant), key, fingerprint(http, request), payment, new JsonResponses(http)));
    }

    @GetMapping("/{paymentId}")
    PaymentDetails payment(@RequestHeader(TENANT_HEADER) UUID tenant, @PathVariable UUID paymentId) {
        return PaymentDetails.of(payments.view(new TenantId(tenant), new PaymentId(paymentId)));
    }

    /** Gives back all or part of a merchant payment. The refund is a payment of its own. */
    @PostMapping("/{paymentId}/refunds")
    ResponseEntity<byte[]> refund(
            @RequestHeader(TENANT_HEADER) UUID tenant,
            @PathVariable UUID paymentId,
            @Valid @RequestBody RefundRequest request,
            HttpServletRequest http) {
        IdempotencyKey key = key(http);
        return respond(payments.refund(
                new TenantId(tenant),
                key,
                fingerprint(http, request),
                new PaymentId(paymentId),
                Money.of(request.amount(), request.currency()),
                request.reference(),
                new JsonResponses(http)));
    }

    private RequestFingerprint fingerprint(HttpServletRequest http, Object body) {
        return RequestFingerprint.of(http.getMethod() + " " + http.getRequestURI(), canonical.writeValueAsBytes(body));
    }

    private static ResponseEntity<byte[]> respond(Reply reply) {
        StoredResponse response = reply.response();
        HttpStatus status = HttpStatus.valueOf(response.status());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                .contentType(status.isError() ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON);
        if (response.location() != null) {
            builder.location(URI.create(response.location()));
        }
        if (reply.replayed()) {
            builder.header(REPLAYED_HEADER, "true");
        }
        return builder.body(response.body().getBytes(StandardCharsets.UTF_8));
    }

    private static IdempotencyKey key(HttpServletRequest http) {
        String header = http.getHeader(IdempotencyKey.HEADER);
        try {
            if (header == null) {
                throw new IllegalArgumentException(
                        "this request moves money, so it needs an " + IdempotencyKey.HEADER + " header");
            }
            return IdempotencyKey.fromHeader(header);
        } catch (IllegalArgumentException e) {
            ProblemDetail problem = PaymentProblems.of(
                    HttpStatus.BAD_REQUEST, "idempotency-key-required", "Missing or malformed idempotency key", e);
            throw new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, e);
        }
    }

    /** Writes results as text once. Every retry gets that same text. */
    private final class JsonResponses implements PaymentService.Responses {

        private final String path;

        JsonResponses(HttpServletRequest http) {
            this.path = http.getRequestURI();
        }

        @Override
        public StoredResponse of(Payment payment) {
            HttpStatus status = payment.state().isFinal() ? HttpStatus.CREATED : HttpStatus.ACCEPTED;
            return new StoredResponse(
                    status.value(),
                    "/v1/payments/" + payment.id(),
                    json.writeValueAsString(PaymentResponse.of(payment)));
        }

        @Override
        public StoredResponse of(PaymentException refusal) {
            ProblemDetail problem = PaymentProblems.of(refusal);
            problem.setInstance(URI.create(path));
            return new StoredResponse(problem.getStatus(), null, json.writeValueAsString(problem));
        }
    }
}
