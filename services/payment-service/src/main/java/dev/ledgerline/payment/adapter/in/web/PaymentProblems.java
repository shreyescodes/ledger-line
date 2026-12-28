package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.payment.domain.PaymentException;
import dev.ledgerline.payment.domain.PaymentException.AccountNotAllowed;
import dev.ledgerline.payment.domain.PaymentException.AddressTaken;
import dev.ledgerline.payment.domain.PaymentException.CollectRequestClosed;
import dev.ledgerline.payment.domain.PaymentException.InvalidPayment;
import dev.ledgerline.payment.domain.PaymentException.NotRefundable;
import dev.ledgerline.payment.domain.PaymentException.RefundTooLarge;
import dev.ledgerline.payment.domain.PaymentException.UnknownAddress;
import dev.ledgerline.payment.domain.PaymentException.UnknownCollectRequest;
import dev.ledgerline.payment.domain.PaymentException.UnknownPayment;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/** The API's problem responses (RFC 9457), with stable type URIs. */
final class PaymentProblems {

    private PaymentProblems() {}

    /** No default branch: the compiler insists that every refusal has a problem type. */
    static ProblemDetail of(PaymentException refusal) {
        return switch (refusal) {
            case UnknownPayment e -> of(HttpStatus.NOT_FOUND, "unknown-payment", "Unknown payment", e);
            case InvalidPayment e -> of(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-payment", "Invalid payment", e);
            case NotRefundable e -> of(HttpStatus.UNPROCESSABLE_CONTENT, "not-refundable", "Not refundable", e);
            case AccountNotAllowed e ->
                of(HttpStatus.UNPROCESSABLE_CONTENT, "account-not-allowed", "Account not allowed", e);
            case UnknownAddress e -> of(HttpStatus.NOT_FOUND, "unknown-address", "Unknown payment address", e);
            case AddressTaken e -> of(HttpStatus.CONFLICT, "address-taken", "Payment address taken", e);
            case UnknownCollectRequest e ->
                of(HttpStatus.NOT_FOUND, "unknown-collect-request", "Unknown collect request", e);
            case CollectRequestClosed e ->
                of(HttpStatus.CONFLICT, "collect-request-closed", "Collect request closed", e);
            case RefundTooLarge e -> of(HttpStatus.UNPROCESSABLE_CONTENT, "refund-too-large", "Refund too large", e);
        };
    }

    static ProblemDetail of(HttpStatus status, String type, String title, Exception e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setType(URI.create("urn:ledgerline:problem:" + type));
        problem.setTitle(title);
        return problem;
    }
}
