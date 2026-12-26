package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.payment.application.KeyReusedException;
import dev.ledgerline.payment.domain.PaymentException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Turns exceptions into problem responses. Refusals of write requests don't come this way: they are
 * stored with their idempotency key, so a retry gets the same answer.
 */
@RestControllerAdvice
class PaymentProblemHandler {

    @ExceptionHandler(PaymentException.class)
    ProblemDetail refused(PaymentException e) {
        return PaymentProblems.of(e);
    }

    @ExceptionHandler(KeyReusedException.class)
    ProblemDetail keyReused(KeyReusedException e) {
        return PaymentProblems.of(
                HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused", "Idempotency key already used", e);
    }

    /** Unknown ISO 4217 codes and similar bad values that passed the request's shape checks. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badValue(IllegalArgumentException e) {
        return PaymentProblems.of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-value", "Invalid value", e);
    }
}
