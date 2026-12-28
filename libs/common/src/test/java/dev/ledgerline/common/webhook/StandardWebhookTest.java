package dev.ledgerline.common.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class StandardWebhookTest {

    private static final String SECRET =
            StandardWebhook.secret("test-only-key-of-32-bytes-123456".getBytes(StandardCharsets.UTF_8));
    private static final byte[] BODY = "{\"type\":\"payment.completed\"}".getBytes(StandardCharsets.UTF_8);
    private static final Instant SENT_AT = Instant.ofEpochSecond(1_798_761_600);
    /** Merchants use other people's code to check signatures, so ours can't be its own yardstick. */
    private static final String FROM_OPENSSL = "v1,WUhu4tv0R342tECCrPK0x9GXJ+cNh6KfXSbNDsccHyY=";

    @Test
    void matchesAnIndependentImplementation() {
        assertThat(SECRET).isEqualTo("whsec_dGVzdC1vbmx5LWtleS1vZi0zMi1ieXRlcy0xMjM0NTY=");
        assertThat(StandardWebhook.sign(SECRET, "msg_1", SENT_AT, BODY)).isEqualTo(FROM_OPENSSL);
        assertThat(StandardWebhook.isGenuine(FROM_OPENSSL, SECRET, "msg_1", "1798761600", BODY))
                .isTrue();
    }

    @Test
    void idTimeAndBodyAreAllSigned() {
        byte[] changed = "{\"type\":\"payment.failed\"}".getBytes(StandardCharsets.UTF_8);

        assertThat(StandardWebhook.isGenuine(FROM_OPENSSL, SECRET, "msg_2", "1798761600", BODY))
                .isFalse();
        assertThat(StandardWebhook.isGenuine(FROM_OPENSSL, SECRET, "msg_1", "1798761601", BODY))
                .isFalse();
        assertThat(StandardWebhook.isGenuine(FROM_OPENSSL, SECRET, "msg_1", "1798761600", changed))
                .isFalse();
    }

    @Test
    void oneGoodSignatureIsEnoughWhileTheSecretIsReplaced() {
        String older = StandardWebhook.secret("another-key-of-exactly-32-bytes!".getBytes(StandardCharsets.UTF_8));
        String both = StandardWebhook.sign(older, "msg_1", SENT_AT, BODY) + " " + FROM_OPENSSL;

        for (String secret : new String[] {SECRET, older}) {
            assertThat(StandardWebhook.isGenuine(both, secret, "msg_1", "1798761600", BODY))
                    .isTrue();
        }
        assertThat(StandardWebhook.isGenuine("", SECRET, "msg_1", "1798761600", BODY))
                .isFalse();
    }

    @Test
    void refusesKeysThatTheSpecificationDoesNotAllow() {
        assertThatThrownBy(() -> StandardWebhook.secret(new byte[23])).hasMessageContaining("24 to 64 bytes");
        assertThatThrownBy(() -> StandardWebhook.secret(new byte[65])).hasMessageContaining("24 to 64 bytes");
        assertThatThrownBy(() -> StandardWebhook.sign("dGVzdA==", "msg_1", SENT_AT, BODY))
                .hasMessageContaining("whsec_");
    }
}
