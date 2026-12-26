package dev.ledgerline.reconciliation.adapter.in.web;

import dev.ledgerline.reconciliation.application.Unavailable;
import dev.ledgerline.reconciliation.domain.ReconciliationException;
import dev.ledgerline.reconciliation.domain.ReconciliationException.DayNotOver;
import dev.ledgerline.reconciliation.domain.ReconciliationException.InvalidResolution;
import dev.ledgerline.reconciliation.domain.ReconciliationException.NotOpen;
import dev.ledgerline.reconciliation.domain.ReconciliationException.OutOfOrder;
import dev.ledgerline.reconciliation.domain.ReconciliationException.ResolutionRefused;
import dev.ledgerline.reconciliation.domain.ReconciliationException.UnknownBreak;
import dev.ledgerline.reconciliation.domain.ReconciliationException.UnknownDay;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** The API's problem responses (RFC 9457), with stable type URIs. */
@RestControllerAdvice
class ReconciliationProblemHandler {

    /** No default branch: the compiler insists that every refusal has a problem type. */
    @ExceptionHandler(ReconciliationException.class)
    ProblemDetail refused(ReconciliationException refusal) {
        return switch (refusal) {
            case UnknownBreak e -> of(HttpStatus.NOT_FOUND, "unknown-break", "Unknown break", e);
            case UnknownDay e -> of(HttpStatus.NOT_FOUND, "unknown-day", "Day never reconciled", e);
            case DayNotOver e -> of(HttpStatus.UNPROCESSABLE_CONTENT, "day-not-over", "Day not over", e);
            case OutOfOrder e -> of(HttpStatus.CONFLICT, "day-out-of-order", "Another day comes first", e);
            case NotOpen e -> of(HttpStatus.CONFLICT, "break-not-open", "Break not open", e);
            case InvalidResolution e ->
                of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-resolution", "Resolution doesn't fit", e);
            case ResolutionRefused e ->
                of(HttpStatus.UNPROCESSABLE_CONTENT, "resolution-refused", "Refused by the ledger", e);
        };
    }

    /** Only before anything was decided. After that, the break is RESOLVING and the answer a 202. */
    @ExceptionHandler(Unavailable.class)
    ProblemDetail unavailable(Unavailable e) {
        return of(HttpStatus.SERVICE_UNAVAILABLE, "service-unavailable", "Another service can't be reached", e);
    }

    /** Unknown ISO 4217 codes and similar bad values that passed the request's shape checks. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badValue(IllegalArgumentException e) {
        return of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-value", "Invalid value", e);
    }

    private static ProblemDetail of(HttpStatus status, String type, String title, Exception e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setType(URI.create("urn:ledgerline:problem:" + type));
        problem.setTitle(title);
        return problem;
    }
}
