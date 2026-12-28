package dev.ledgerline.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WebhookEndpointTest {

    private static final Instant NOW = Instant.parse("2026-12-28T09:30:00Z");
    private static final Duration A_DAY = Duration.ofDays(1);

    private final WebhookEndpoint endpoint = WebhookEndpoint.create(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), URI.create("https://shop.example/"), NOW);

    @Test
    void aNewEndpointHasOneSecret() {
        assertThat(endpoint.secretsInUse(NOW, A_DAY)).containsExactly(1);
    }

    @Test
    void theOldSecretStaysInUseForAWhile() {
        WebhookEndpoint replaced = endpoint.withNextSecret(NOW);

        assertThat(replaced.secretsInUse(NOW, A_DAY)).containsExactly(2, 1);
        assertThat(replaced.secretsInUse(NOW.plus(A_DAY).minusMillis(1), A_DAY)).containsExactly(2, 1);
        assertThat(replaced.secretsInUse(NOW.plus(A_DAY), A_DAY)).containsExactly(2);
    }
}
