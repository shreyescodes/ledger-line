package dev.ledgerline.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class IdempotencyKeyTest {

    @Test
    void quotedAndBareHeadersAreTheSameKey() {
        assertThat(IdempotencyKey.fromHeader("\"8e03978e-40d5-43e8-bc93-6894a57f9324\""))
                .isEqualTo(IdempotencyKey.fromHeader(" 8e03978e-40d5-43e8-bc93-6894a57f9324 "));
        assertThat(IdempotencyKey.fromHeader("tenant-4821:1007").value()).isEqualTo("tenant-4821:1007");
    }

    @Test
    void refusesEmptyOverlongAndUnprintableKeys() {
        for (String bad : new String[] {"", "\"\"", "\"", "two words", "tab\there", "emoji-\u2615", "back\\slash"}) {
            assertThatThrownBy(() -> IdempotencyKey.fromHeader(bad))
                    .as("key <%s>", bad)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new IdempotencyKey("k".repeat(255)).value()).hasSize(255);
        assertThatThrownBy(() -> new IdempotencyKey("k".repeat(256))).isInstanceOf(IllegalArgumentException.class);
    }
}
