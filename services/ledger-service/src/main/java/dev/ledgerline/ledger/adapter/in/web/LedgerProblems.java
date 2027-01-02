package dev.ledgerline.ledger.adapter.in.web;

import dev.ledgerline.ledger.domain.AccountCurrencyMismatchException;
import dev.ledgerline.ledger.domain.HoldNotActiveException;
import dev.ledgerline.ledger.domain.InsufficientFundsException;
import dev.ledgerline.ledger.domain.InvalidHoldException;
import dev.ledgerline.ledger.domain.InvalidPartsException;
import dev.ledgerline.ledger.domain.InvalidTransactionException;
import dev.ledgerline.ledger.domain.LedgerException;
import dev.ledgerline.ledger.domain.SystemAccountExistsException;
import dev.ledgerline.ledger.domain.UnknownAccountException;
import dev.ledgerline.ledger.domain.UnknownHoldException;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** The ledger's problem responses (RFC 9457), with stable type URIs. */
final class LedgerProblems {

    private LedgerProblems() {}

    /** No default branch: the compiler insists that every refusal has a problem type. */
    static ProblemDetail of(LedgerException refusal) {
        return switch (refusal) {
            case UnknownAccountException e -> of(HttpStatus.NOT_FOUND, "unknown-account", "Unknown account", e);
            case UnknownHoldException e -> of(HttpStatus.NOT_FOUND, "unknown-hold", "Unknown hold", e);
            case HoldNotActiveException e -> of(HttpStatus.CONFLICT, "hold-not-active", "Hold already resolved", e);
            case InsufficientFundsException e ->
                of(HttpStatus.UNPROCESSABLE_CONTENT, "insufficient-funds", "Insufficient funds", e);
            case InvalidHoldException e -> of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-hold", "Invalid hold", e);
            case InvalidPartsException e -> of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-parts", "Invalid parts", e);
            case SystemAccountExistsException e ->
                of(HttpStatus.CONFLICT, "system-account-exists", "System account already exists", e);
            case InvalidTransactionException e ->
                of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-transaction", "Invalid transaction", e);
            case AccountCurrencyMismatchException e ->
                of(HttpStatus.UNPROCESSABLE_CONTENT, "currency-mismatch", "Currency mismatch", e);
        };
    }

    static ProblemDetail of(HttpStatus status, String type, String title, Exception e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setType(URI.create("urn:ledgerline:problem:" + type));
        problem.setTitle(title);
        return problem;
    }
}
