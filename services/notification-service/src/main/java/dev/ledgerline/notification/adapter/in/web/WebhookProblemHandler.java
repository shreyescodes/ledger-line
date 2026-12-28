package dev.ledgerline.notification.adapter.in.web;

import dev.ledgerline.notification.domain.WebhookException;
import dev.ledgerline.notification.domain.WebhookException.EndpointExists;
import dev.ledgerline.notification.domain.WebhookException.TooManyEndpoints;
import dev.ledgerline.notification.domain.WebhookException.UnknownDelivery;
import dev.ledgerline.notification.domain.WebhookException.UnknownEndpoint;
import dev.ledgerline.notification.domain.WebhookException.UrlNotAllowed;
import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Turns exceptions into problem responses (RFC 9457), with stable type URIs. */
@RestControllerAdvice
class WebhookProblemHandler {

    /** No default branch: the compiler insists that every refusal has a problem type. */
    @ExceptionHandler(WebhookException.class)
    ProblemDetail refused(WebhookException refusal) {
        return switch (refusal) {
            case UnknownEndpoint e ->
                problem(HttpStatus.NOT_FOUND, "unknown-webhook-endpoint", "Unknown webhook endpoint", e);
            case UnknownDelivery e ->
                problem(HttpStatus.NOT_FOUND, "unknown-webhook-delivery", "Unknown webhook delivery", e);
            case UrlNotAllowed e ->
                problem(HttpStatus.UNPROCESSABLE_CONTENT, "webhook-url-not-allowed", "Webhook URL not allowed", e);
            case EndpointExists e ->
                problem(HttpStatus.CONFLICT, "webhook-endpoint-exists", "Webhook endpoint exists", e);
            case TooManyEndpoints e ->
                problem(HttpStatus.CONFLICT, "too-many-webhook-endpoints", "Too many webhook endpoints", e);
        };
    }

    /** Text that isn't a URL, and similar bad values that passed the request's shape checks. */
    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badValue(IllegalArgumentException e) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "invalid-value", "Invalid value", e);
    }

    private static ProblemDetail problem(HttpStatus status, String type, String title, Exception e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, e.getMessage());
        problem.setType(URI.create("urn:ledgerline:problem:" + type));
        problem.setTitle(title);
        return problem;
    }
}
