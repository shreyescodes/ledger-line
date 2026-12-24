package dev.ledgerline.ledger.adapter.in.web;

import dev.ledgerline.common.money.CurrencyMismatchException;
import dev.ledgerline.ledger.application.IdempotencyKeyInUseException;
import dev.ledgerline.ledger.application.IdempotencyKeyReusedException;
import dev.ledgerline.ledger.application.PostingContentionException;
import dev.ledgerline.ledger.domain.LedgerException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Turns exceptions into problem responses. Refusals of idempotent requests don't come this way:
 * {@link IdempotentEndpoint} stores those, so a retry gets the same answer.
 */
@RestControllerAdvice
class LedgerProblemHandler {

    @ExceptionHandler(LedgerException.class)
    ProblemDetail refused(LedgerException e) {
        return LedgerProblems.of(e);
    }

    @ExceptionHandler(CurrencyMismatchException.class)
    ProblemDetail currencyMismatch(CurrencyMismatchException e) {
        return LedgerProblems.of(HttpStatus.UNPROCESSABLE_CONTENT, "currency-mismatch", "Currency mismatch", e);
    }

    @ExceptionHandler(PostingContentionException.class)
    ProblemDetail contention(PostingContentionException e) {
        return LedgerProblems.of(HttpStatus.CONFLICT, "posting-contention", "Too much contention, retry later", e);
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        return LedgerProblems.of(
                HttpStatus.UNPROCESSABLE_CONTENT, "idempotency-key-reused", "Idempotency key already used", e);
    }

    @ExceptionHandler(IdempotencyKeyInUseException.class)
    ResponseEntity<ProblemDetail> keyInUse(IdempotencyKeyInUseException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .header(HttpHeaders.RETRY_AFTER, "1")
                .body(LedgerProblems.of(
                        HttpStatus.CONFLICT, "idempotency-key-in-use", "Request still being processed", e));
    }

    /** Unknown ISO 4217 codes and similar bad values that passed the request's shape checks. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badValue(IllegalArgumentException e) {
        return LedgerProblems.of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-value", "Invalid value", e);
    }
}
