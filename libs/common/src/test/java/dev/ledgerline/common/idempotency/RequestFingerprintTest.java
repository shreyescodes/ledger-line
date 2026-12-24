package dev.ledgerline.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class RequestFingerprintTest {

    @Test
    void theSameRequestHasTheSameFingerprint() {
        assertThat(of("POST /v1/transfers", "{\"amount\":1}")).isEqualTo(of("POST /v1/transfers", "{\"amount\":1}"));
        RequestFingerprint fingerprint = of("POST /v1/transfers", "{}");
        assertThat(RequestFingerprint.ofBytes(fingerprint.toBytes())).isEqualTo(fingerprint);
    }

    @Test
    void anyDifferenceChangesIt() {
        RequestFingerprint original = of("POST /v1/transfers", "{\"amount\":1}");

        assertThat(of("POST /v1/transfers", "{\"amount\":2}")).isNotEqualTo(original);
        assertThat(of("POST /v1/holds", "{\"amount\":1}")).isNotEqualTo(original);
        assertThat(of("ab", "c")).as("operation and payload don't run together").isNotEqualTo(of("a", "bc"));
    }

    @Test
    void onlyAcceptsSha256Bytes() {
        assertThatThrownBy(() -> RequestFingerprint.ofBytes(new byte[31])).isInstanceOf(IllegalArgumentException.class);
    }

    private static RequestFingerprint of(String operation, String payload) {
        return RequestFingerprint.of(operation, payload.getBytes(StandardCharsets.UTF_8));
    }
}
