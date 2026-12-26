package dev.ledgerline.payment;

import dev.ledgerline.common.webhook.WebhookSignature;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;

/** Writes webhooks the way the PSP does. */
final class PspWebhooks {

    static final String SECRET = "payment-test-secret-payment-test-secret";
    static final String OLD_SECRET = "older-payment-secret-older-payment-secret";

    private PspWebhooks() {}

    static String updated(UUID event, UUID payment, String status, long amount) {
        return """
                {"id":"%s","type":"payment.updated","occurredAt":"2026-11-02T14:00:00Z","paymentId":"%s",
                 "pspRef":"psp_hook","status":"%s","reason":%s,"amount":%d,"currency":"INR"}""".formatted(event, payment, status, status.equals("DECLINED") ? "\"DECLINED_BY_BANK\"" : null, amount);
    }

    static String chargeback(UUID event, UUID chargeback, UUID payment, long amount, long fee) {
        return """
                {"id":"%s","type":"chargeback.created","occurredAt":"2026-11-02T14:00:00Z","paymentId":"%s",
                 "pspRef":"psp_hook","amount":%d,"currency":"INR","chargebackId":"%s","fee":%d}""".formatted(event, payment, amount, chargeback, fee);
    }

    static String sign(String body, Clock clock) {
        return WebhookSignature.sign(SECRET, clock.instant(), body.getBytes(StandardCharsets.UTF_8));
    }
}
