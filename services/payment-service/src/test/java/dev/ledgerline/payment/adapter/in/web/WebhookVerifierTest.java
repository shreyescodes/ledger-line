package dev.ledgerline.payment.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import dev.ledgerline.common.webhook.WebhookSignature;
import dev.ledgerline.common.webhook.WebhookSignature.Verdict;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class WebhookVerifierTest {

    private static final Instant NOW = Instant.parse("2026-12-25T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String SECRET = "a-secret-of-at-least-32-characters";
    private static final byte[] BODY = "{}".getBytes(StandardCharsets.UTF_8);

    /** Otherwise the first webhook would find out, and the PSP would only see errors. */
    @Test
    void aSecretThatIsTooShortStopsTheServiceFromStarting() {
        assertThatIllegalArgumentException().isThrownBy(() -> verifier(List.of(SECRET, "short")));
    }

    @Test
    void withoutASecretNothingIsBelieved() {
        String signature = WebhookSignature.sign(SECRET, NOW, BODY);

        assertThat(verifier(List.of(SECRET)).check(signature, BODY)).isEqualTo(Verdict.VALID);
        assertThat(verifier(List.of()).check(signature, BODY)).isEqualTo(Verdict.FORGED);
    }

    private static WebhookVerifier verifier(List<String> secrets) {
        return new WebhookVerifier(secrets, Duration.ofMinutes(5), CLOCK);
    }
}
