package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.payment.adapter.in.web.RateLimitInterceptor.TooManyRequests;
import dev.ledgerline.payment.application.KeyReusedException;
import dev.ledgerline.payment.application.Ledger;
import dev.ledgerline.payment.domain.PaymentException;
import java.net.URI;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Turns exceptions into problem responses. Refusals of write requests don't come this way: they are
 * stored with their idempotency key, so a retry gets the same answer.
 */
@RestControllerAdvice
class PaymentProblemHandler {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentProblemHandler.class);

    @ExceptionHandler(PaymentException.class)
    ProblemDetail refused(PaymentException e) {
        return PaymentProblems.of(e);
    }

    @ExceptionHandler(KeyReusedException.class)
    ProblemDetail keyReused(KeyReusedException e) {
        return PaymentProblems.of(
                HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused", "Idempotency key already used", e);
    }

    /** Payments wait for the ledger by themselves. This is for requests that need its answer at once. */
    @ExceptionHandler(Ledger.Unavailable.class)
    ProblemDetail ledgerUnavailable(Ledger.Unavailable e) {
        LOG.warn("Couldn't answer a request without the ledger", e);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                HttpStatus.SERVICE_UNAVAILABLE, "the ledger can't be reached; try again later");
        problem.setType(URI.create("urn:ledgerline:problem:ledger-unavailable"));
        problem.setTitle("Ledger unavailable");
        return problem;
    }

    @ExceptionHandler(TooManyRequests.class)
    ResponseEntity<ProblemDetail> tooManyRequests(TooManyRequests e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(e.seconds()))
                .body(PaymentProblems.of(HttpStatus.TOO_MANY_REQUESTS, "too-many-requests", "Too many requests", e));
    }

    /** Unknown ISO 4217 codes and similar bad values that passed the request's shape checks. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badValue(IllegalArgumentException e) {
        return PaymentProblems.of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-value", "Invalid value", e);
    }
}
