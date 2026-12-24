package dev.ledgerline.payment.adapter.in.web;

import dev.ledgerline.common.webhook.WebhookSignature;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

/** Checks that a webhook comes from the PSP. Without a secret it accepts nothing. */
public final class WebhookVerifier {

    private final List<String> secrets;
    private final Duration tolerance;
    private final Clock clock;

    /**
     * Checks against these secrets.
     *
     * @param secrets the current one, and the previous one while it is being replaced
     * @param tolerance how old a signature may be
     */
    public WebhookVerifier(List<String> secrets, Duration tolerance, Clock clock) {
        secrets.forEach(WebhookSignature::requireUsable);
        this.secrets = List.copyOf(secrets);
        this.tolerance = tolerance;
        this.clock = clock;
    }

    WebhookSignature.Verdict check(String signature, byte[] body) {
        return WebhookSignature.verify(signature, body, secrets, clock.instant(), tolerance);
    }
}
