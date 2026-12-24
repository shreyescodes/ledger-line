package dev.ledgerline.common.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.webhook.WebhookSignature.Verdict;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookSignatureTest {

    private static final String SECRET = "test-secret-test-secret-test-secret";
    private static final String OLD_SECRET = "older-secret-older-secret-older-secret";
    private static final byte[] BODY = "{\"id\":\"evt_1\",\"amount\":100}".getBytes(StandardCharsets.UTF_8);
    private static final Instant SIGNED_AT = Instant.ofEpochSecond(1_798_761_600);
    private static final Duration TOLERANCE = Duration.ofMinutes(5);
    /** Sender and receiver share this class, so they would agree on a wrong algorithm too. This value is from openssl. */
    private static final String FROM_OPENSSL =
            "t=1798761600,v1=51291fcc514d132692d7184b2d13bd7f1c34acfcfb672f5316c0ede89e3670b7";

    @Test
    void matchesAnIndependentImplementation() {
        assertThat(WebhookSignature.sign(SECRET, SIGNED_AT, BODY)).isEqualTo(FROM_OPENSSL);
        assertThat(verify(FROM_OPENSSL, BODY, SIGNED_AT)).isEqualTo(Verdict.VALID);
    }

    @Test
    void anyChangeMakesItAForgery() {
        byte[] changed = "{\"id\":\"evt_1\",\"amount\":900}".getBytes(StandardCharsets.UTF_8);

        assertThat(verify(FROM_OPENSSL, changed, SIGNED_AT)).isEqualTo(Verdict.FORGED);
        assertThat(verify(FROM_OPENSSL.replace("1798761600", "1798761601"), BODY, SIGNED_AT))
                .as("the time is signed as well")
                .isEqualTo(Verdict.FORGED);
        assertThat(verify(WebhookSignature.sign(OLD_SECRET, SIGNED_AT, BODY), BODY, SIGNED_AT))
                .isEqualTo(Verdict.FORGED);
    }

    @Test
    void aRecordedWebhookIsOnlyGoodForAShortTime() {
        assertThat(verify(FROM_OPENSSL, BODY, SIGNED_AT.plus(TOLERANCE))).isEqualTo(Verdict.VALID);
        assertThat(verify(FROM_OPENSSL, BODY, SIGNED_AT.plus(TOLERANCE).plusSeconds(1)))
                .isEqualTo(Verdict.OUTSIDE_TOLERANCE);
        assertThat(verify(FROM_OPENSSL, BODY, SIGNED_AT.minus(TOLERANCE).minusSeconds(1)))
                .isEqualTo(Verdict.OUTSIDE_TOLERANCE);
    }

    @Test
    void theSecretCanBeReplacedWithoutLosingWebhooks() {
        List<String> both = List.of(SECRET, OLD_SECRET);

        for (String secret : both) {
            String header = WebhookSignature.sign(secret, SIGNED_AT, BODY);
            assertThat(WebhookSignature.verify(header, BODY, both, SIGNED_AT, TOLERANCE))
                    .isEqualTo(Verdict.VALID);
        }
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(
            strings = {"", "v1=00ff", "t=1798761600", "t=soon,v1=00ff", "t=1798761600,v1=xyz", "t=1798761600,v1=0"})
    void rejectsWhatIsNotASignature(String header) {
        assertThat(verify(header, BODY, SIGNED_AT)).isEqualTo(Verdict.MALFORMED);
    }

    @Test
    void insistsOnALongSecret() {
        assertThatThrownBy(() -> WebhookSignature.sign("short", SIGNED_AT, BODY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Verdict verify(String header, byte[] body, Instant now) {
        return WebhookSignature.verify(header, body, List.of(SECRET), now, TOLERANCE);
    }
}
