package dev.ledgerline.payment.adapter.out.psp;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.PaymentTerms;
import dev.ledgerline.payment.domain.PspAnswer;
import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse;

/**
 * One request to the PSP and what its response means. The rule behind it (ADR-0006): only an answer
 * that we fully understand is definite. Everything else, in doubt too, is no answer.
 */
public final class PspClient {

    private final RestClient http;

    public PspClient(RestClient http) {
        this.http = http;
    }

    private enum Kind {
        PAY_IN,
        PAY_OUT,
        ON_US;

        static Kind of(PaymentTerms terms) {
            if (terms.payer() == null) {
                return PAY_IN;
            }
            return terms.payee() == null ? PAY_OUT : ON_US;
        }
    }

    /** Each tenant has an account of its own at the PSP, under its tenant id. That is who gets settled. */
    private record SubmitRequest(
            UUID account, UUID paymentId, Kind kind, long amount, String currency, Instant validUntil) {}

    /** Any response, good or bad. What it doesn't have is null. */
    private record Body(
            UUID paymentId, String pspRef, String status, String reason, Long amount, String currency, String code) {}

    PspAnswer submit(PaymentTerms terms, Instant validUntil) {
        SubmitRequest request = new SubmitRequest(
                terms.tenant().value(),
                terms.id().value(),
                Kind.of(terms),
                terms.amount().amount(),
                terms.amount().currency().code(),
                validUntil);
        return http.post().uri("/psp/payments").body(request).exchange((_, response) -> {
            int status = response.getStatusCode().value();
            if (status == 400 || status == 422) {
                // It understood nothing or didn't like it. Either way it didn't execute it.
                return new PspAnswer.Declined("REJECTED_BY_PSP");
            }
            return status == 200 ? result(terms, response) : noAnswer(status);
        });
    }

    PspAnswer status(PaymentTerms terms) {
        return http.get().uri("/psp/payments/{id}", terms.id().value()).exchange((_, response) -> {
            int status = response.getStatusCode().value();
            if (status == 404) {
                // A 404 also comes from a wrong address. That must never cancel a payment.
                Body body = response.bodyTo(Body.class);
                return body != null && "PAYMENT_NOT_FOUND".equals(body.code())
                        ? new PspAnswer.NotFound()
                        : noAnswer(status);
            }
            return status == 200 ? result(terms, response) : noAnswer(status);
        });
    }

    /** What an exception says about whether the request got out. */
    static PspAnswer failure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConnectException || cause instanceof HttpConnectTimeoutException) {
                return new PspAnswer.NeverSent("no connection");
            }
        }
        return new PspAnswer.NoAnswer(
                error.getClass().getSimpleName() + (error.getMessage() == null ? "" : ": " + error.getMessage()));
    }

    private static PspAnswer result(PaymentTerms terms, ConvertibleClientHttpResponse response) throws IOException {
        Body body = response.bodyTo(Body.class);
        if (body == null || !terms.id().value().equals(body.paymentId()) || body.status() == null) {
            return new PspAnswer.NoAnswer("the response isn't about this payment");
        }
        return switch (body.status()) {
            case "SUCCEEDED" ->
                body.amount() == null || body.currency() == null
                        ? new PspAnswer.NoAnswer("a success without an amount")
                        : new PspAnswer.Succeeded(body.pspRef(), Money.of(body.amount(), body.currency()));
            case "DECLINED" -> new PspAnswer.Declined(body.reason() == null ? "DECLINED" : body.reason());
            case "PROCESSING" -> new PspAnswer.Processing();
            default -> new PspAnswer.NoAnswer("unknown status " + body.status());
        };
    }

    private static PspAnswer noAnswer(int status) {
        return new PspAnswer.NoAnswer("status " + status);
    }
}
