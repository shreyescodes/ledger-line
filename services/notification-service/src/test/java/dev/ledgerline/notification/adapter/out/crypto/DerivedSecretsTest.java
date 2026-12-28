package dev.ledgerline.notification.adapter.out.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class DerivedSecretsTest {

    private static final UUID ENDPOINT = UUID.fromString("0199c1f2-7a10-7000-8000-000000000001");

    private final DerivedSecrets secrets = new DerivedSecrets("test-only-key-for-webhook-secrets");

    /**
     * The expected value is from Python. If this test fails after a change, that change would replace
     * every merchant's secret without telling them.
     */
    @Test
    void staysTheSameForever() {
        assertThat(secrets.of(ENDPOINT, 1)).isEqualTo("whsec_nm1ARh2vgLeYm0kC/wl1btrrTuye27wws7+yAadPsBo=");
    }

    @Test
    void differsForEachEndpointVersionAndKey() {
        assertThat(new String[] {
                    secrets.of(ENDPOINT, 1),
                    secrets.of(ENDPOINT, 2),
                    secrets.of(UUID.fromString("0199c1f2-7a10-7000-8000-000000000002"), 1),
                    new DerivedSecrets("another-test-key-for-webhook-secrets").of(ENDPOINT, 1)
                })
                .doesNotHaveDuplicates();
    }

    @Test
    void refusesToStartWithoutAProperKey() {
        assertThatThrownBy(() -> new DerivedSecrets("")).hasMessageContaining("at least 32 characters");
    }
}
