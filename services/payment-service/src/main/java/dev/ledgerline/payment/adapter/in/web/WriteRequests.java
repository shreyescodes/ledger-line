package dev.ledgerline.payment.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.payment.adapter.in.web.ApiTypes.PaymentResponse;
import dev.ledgerline.payment.application.PaymentService;
import dev.ledgerline.payment.application.PaymentService.Reply;
import dev.ledgerline.payment.application.StoredResponse;
import dev.ledgerline.payment.domain.Payment;
import dev.ledgerline.payment.domain.PaymentException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * What all requests with an idempotency key have in common (ADR-0023): reading the key, recognising
 * a repeated request, and answers that are written as text once, so every retry gets the same text.
 */
@Component
class WriteRequests {

    private static final String REPLAYED_HEADER = "Idempotency-Replayed";

    private final JsonMapper json;
    private final JsonMapper canonical;

    WriteRequests(JsonMapper json) {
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

    static IdempotencyKey key(HttpServletRequest http) {
        String header = http.getHeader(IdempotencyKey.HEADER);
        try {
            if (header == null) {
                throw new IllegalArgumentException("this request must not be carried out twice, so it needs an "
                        + IdempotencyKey.HEADER + " header");
            }
            return IdempotencyKey.fromHeader(header);
        } catch (IllegalArgumentException e) {
            ProblemDetail problem = PaymentProblems.of(
                    HttpStatus.BAD_REQUEST, "idempotency-key-required", "Missing or malformed idempotency key", e);
            throw new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, e);
        }
    }

    /** For a request without a body. */
    static RequestFingerprint fingerprint(HttpServletRequest http) {
        return RequestFingerprint.of(line(http), new byte[0]);
    }

    RequestFingerprint fingerprint(HttpServletRequest http, Object body) {
        return RequestFingerprint.of(line(http), canonical.writeValueAsBytes(body));
    }

    private static String line(HttpServletRequest http) {
        return http.getMethod() + " " + http.getRequestURI();
    }

    StoredResponse answer(HttpStatus status, String location, Object body) {
        return new StoredResponse(status.value(), location, json.writeValueAsString(body));
    }

    StoredResponse refusal(PaymentException refusal, HttpServletRequest http) {
        ProblemDetail problem = PaymentProblems.of(refusal);
        problem.setInstance(URI.create(http.getRequestURI()));
        return new StoredResponse(problem.getStatus(), null, json.writeValueAsString(problem));
    }

    /** The answers of every request that starts a payment. */
    PaymentService.Responses payment(HttpServletRequest http) {
        return new PaymentService.Responses() {
            @Override
            public StoredResponse of(Payment payment) {
                HttpStatus status = payment.state().isFinal() ? HttpStatus.CREATED : HttpStatus.ACCEPTED;
                return answer(status, "/v1/payments/" + payment.id(), PaymentResponse.of(payment));
            }

            @Override
            public StoredResponse of(PaymentException refusal) {
                return refusal(refusal, http);
            }
        };
    }

    static ResponseEntity<byte[]> respond(Reply reply) {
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
}
