package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.webhook.WebhookSignature;
import dev.ledgerline.common.webhook.WebhookSignature.Verdict;
import dev.ledgerline.payment.application.WebhookService;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.PspAnswer;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives the PSP's webhooks (ADR-0022). Anyone on the internet can call this, so nothing is parsed
 * before the signature is checked. The answer only says that we saved the event; a 2xx stops the
 * PSP from sending it again.
 */
@RestController
class WebhookController {

    private static final Logger LOG = LoggerFactory.getLogger(WebhookController.class);
    private static final int MAX_BODY = 64 * 1024;

    private final WebhookVerifier verifier;
    private final WebhookService webhooks;
    private final JsonMapper json;

    WebhookController(WebhookVerifier verifier, WebhookService webhooks, JsonMapper json) {
        this.verifier = verifier;
        this.webhooks = webhooks;
        this.json = json;
    }

    /** What the PSP sends. Which fields are there depends on the type. */
    record Event(
            UUID id,
            String type,
            Instant occurredAt,
            UUID paymentId,
            String pspRef,
            String status,
            String reason,
            Long amount,
            String currency,
            UUID chargebackId,
            Long fee) {}

    @PostMapping("/psp/webhooks")
    ResponseEntity<Void> receive(HttpServletRequest request) throws IOException {
        // The bytes as they came. Reading them as JSON first and writing them again could change them.
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            return answer(HttpStatus.CONTENT_TOO_LARGE);
        }
        Verdict verdict = verifier.check(request.getHeader(WebhookSignature.HEADER), body);
        if (verdict != Verdict.VALID) {
            // The sender only learns that it was refused. Why is for our eyes.
            LOG.warn("Webhook refused: its signature is {}", verdict);
            return answer(HttpStatus.UNAUTHORIZED);
        }
        try {
            handle(json.readValue(body, Event.class));
            return answer(HttpStatus.NO_CONTENT);
        } catch (JacksonException | MalformedWebhookException e) {
            LOG.error("The PSP sent a webhook we can't read: {}", e.getMessage());
            return answer(HttpStatus.BAD_REQUEST);
        }
    }

    private void handle(Event event) {
        if (event == null) {
            throw new MalformedWebhookException("it is null");
        }
        require(event.id(), "id");
        PaymentId payment = new PaymentId(require(event.paymentId(), "paymentId"));
        switch (require(event.type(), "type")) {
            case "payment.updated" -> webhooks.paymentUpdated(event.id(), payment, result(event));
            case "chargeback.created" -> {
                Money amount = money(event.amount(), event, "amount");
                Money fee = event.fee() == null ? Money.zero(amount.currency()) : money(event.fee(), event, "fee");
                if (!amount.isPositive() || fee.isNegative()) {
                    throw new MalformedWebhookException("a chargeback of " + amount + " with a fee of " + fee);
                }
                webhooks.chargedBack(event.id(), require(event.chargebackId(), "chargebackId"), payment, amount, fee);
            }
            // The PSP may add types. They are accepted, or it would keep sending them.
            default -> LOG.info("Ignored a webhook of type {}", event.type());
        }
    }

    private static PspAnswer result(Event event) {
        return switch (require(event.status(), "status")) {
            case "SUCCEEDED" -> new PspAnswer.Succeeded(event.pspRef(), money(event.amount(), event, "amount"));
            case "DECLINED" -> new PspAnswer.Declined(event.reason() == null ? "DECLINED" : event.reason());
            case "PROCESSING" -> new PspAnswer.Processing();
            default -> throw new MalformedWebhookException("unknown status " + event.status());
        };
    }

    private static Money money(Long amount, Event event, String field) {
        try {
            return Money.of(require(amount, field), require(event.currency(), "currency"));
        } catch (IllegalArgumentException e) {
            throw new MalformedWebhookException(e.getMessage());
        }
    }

    private static <T> T require(T value, String field) {
        if (value == null) {
            throw new MalformedWebhookException("it has no " + field);
        }
        return value;
    }

    private static ResponseEntity<Void> answer(HttpStatus status) {
        return ResponseEntity.status(status).build();
    }

    private static final class MalformedWebhookException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        MalformedWebhookException(String message) {
            super(message);
        }
    }
}
