package dev.ledgerline.ledger.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.ledger.application.IdempotentRequests;
import dev.ledgerline.ledger.application.StoredResponse;
import dev.ledgerline.ledger.domain.LedgerException;
import dev.ledgerline.ledger.domain.TenantId;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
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
 * Puts a write endpoint behind its {@code Idempotency-Key} header (ADR-0015). The response is
 * turned into text once, inside the transaction, and both the first caller and every retry get
 * exactly that text. Retries are marked with {@code Idempotency-Replayed: true}.
 */
@Component
class IdempotentEndpoint {

    static final String REPLAYED_HEADER = "Idempotency-Replayed";

    private final IdempotentRequests requests;
    private final AuditTrail audit;
    private final CreditAdmission admission;
    private final JsonMapper json;
    private final JsonMapper canonical;

    IdempotentEndpoint(IdempotentRequests requests, AuditTrail audit, JsonMapper json, CreditAdmission admission) {
        this.requests = requests;
        this.audit = audit;
        this.admission = admission;
        this.json = json.rebuild()
                .addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class)
                .build();
        // For fingerprints. Hashing the parsed body makes whitespace and field order irrelevant.
        // Leaving nulls out means a new optional field doesn't change the hash of old requests, so
        // retries still match across a deployment.
        this.canonical = json.rebuild()
                .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
                .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
    }

    /**
     * Answers a write request, doing the work only if its key is new.
     *
     * @param body the parsed request body; null if the endpoint takes none
     * @param work does the request; may run more than once if it loses a race
     */
    ResponseEntity<byte[]> handle(HttpServletRequest http, TenantId tenant, Object body, Supplier<Result> work) {
        return handle(http, tenant, body, List.of(), work);
    }

    ResponseEntity<byte[]> handle(
            HttpServletRequest http, TenantId tenant, Object body, List<UUID> credits, Supplier<Result> work) {
        IdempotencyKey key = key(http);
        String path = http.getRequestURI();
        RequestFingerprint fingerprint = RequestFingerprint.of(
                http.getMethod() + " " + path, body == null ? new byte[0] : canonical.writeValueAsBytes(body));

        IdempotentRequests.Reply reply = admission.await(
                tenant,
                credits,
                () -> requests.handle(tenant, key, fingerprint, () -> done(work), refusal -> stored(refusal, path)));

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

    /** Runs in the transaction of the work, so a change and its audit entry are saved together. */
    private StoredResponse done(Supplier<Result> work) {
        Result result = work.get();
        audit.changed(result.target());
        return new StoredResponse(result.status().value(), result.location(), json.writeValueAsString(result.body()));
    }

    private StoredResponse stored(LedgerException refusal, String path) {
        ProblemDetail problem = LedgerProblems.of(refusal);
        problem.setInstance(URI.create(path));
        return new StoredResponse(problem.getStatus(), null, json.writeValueAsString(problem));
    }

    private static IdempotencyKey key(HttpServletRequest http) {
        String header = http.getHeader(IdempotencyKey.HEADER);
        try {
            if (header == null) {
                throw new IllegalArgumentException(
                        "this request changes the books, so it needs an " + IdempotencyKey.HEADER + " header");
            }
            return IdempotencyKey.fromHeader(header);
        } catch (IllegalArgumentException e) {
            ProblemDetail problem = LedgerProblems.of(
                    HttpStatus.BAD_REQUEST, "idempotency-key-required", "Missing or malformed idempotency key", e);
            throw new ErrorResponseException(HttpStatus.BAD_REQUEST, problem, e);
        }
    }

    /**
     * What an endpoint's work produced.
     *
     * @param target what was changed, for the audit log
     * @param location path of the created resource; null if there is none
     */
    record Result(HttpStatus status, String target, String location, Object body) {

        static Result ok(String target, Object body) {
            return new Result(HttpStatus.OK, target, null, body);
        }

        static Result created(String target, Object body) {
            return new Result(HttpStatus.CREATED, target, null, body);
        }

        static Result created(String target, String location, Object body) {
            return new Result(HttpStatus.CREATED, target, location, body);
        }
    }
}
