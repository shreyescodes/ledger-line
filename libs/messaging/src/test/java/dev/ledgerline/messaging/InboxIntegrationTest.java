package dev.ledgerline.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.messaging.inbox.Inbox;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** The inbox's promise: however often an event arrives, its effect happens once. */
@MessagingIntegrationTest
class InboxIntegrationTest {

    @Autowired
    private Inbox inbox;

    @Autowired
    private JdbcTemplate service;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    private final EventEnvelope<Map<String, String>> event = new EventEnvelope<>(
            UUID.randomUUID(), "test.happened", 1, UUID.randomUUID(), "key", Instant.now(), Map.of());

    @Test
    void aRepeatDoesNothing() {
        assertThat(inbox.once("a", event, this::effect)).isTrue();
        assertThat(inbox.once("a", event, this::effect)).isFalse();

        assertThat(effects()).isEqualTo(1);
    }

    /** Happens when a consumer is thought dead, its partition moves on, and it was only slow. */
    @Test
    void fiftyDeliveriesAtTheSameMomentHaveOneEffect() throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(50)) {
            List<Future<Boolean>> deliveries = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                deliveries.add(pool.submit(() -> inbox.once("a", event, this::effect)));
            }
            int handled = 0;
            for (Future<Boolean> delivery : deliveries) {
                handled += delivery.get() ? 1 : 0;
            }
            assertThat(handled).isEqualTo(1);
        }

        assertThat(effects()).isEqualTo(1);
    }

    @Test
    void afterAFailureTheEventCanBeHandledAgain() {
        assertThatThrownBy(() -> inbox.once("a", event, () -> {
                    effect();
                    throw new IllegalStateException("after the effect, before the commit");
                }))
                .isInstanceOf(IllegalStateException.class);
        assertThat(effects()).isZero();

        assertThat(inbox.once("a", event, this::effect)).isTrue();
        assertThat(effects()).isEqualTo(1);
    }

    @Test
    void consumersDoNotShareTheirInbox() {
        assertThat(inbox.once("a", event, this::effect)).isTrue();
        assertThat(inbox.once("b", event, this::effect)).isTrue();

        assertThat(effects()).isEqualTo(2);
    }

    @Test
    void eventsAreForgottenOnlyAfterTheCutoff() {
        inbox.once("a", event, this::effect);

        inbox.forget(Instant.now().minus(Duration.ofHours(1)), 10_000);
        assertThat(inbox.once("a", event, this::effect)).isFalse();

        assertThat(inbox.forget(Instant.now().plus(Duration.ofHours(1)), 10_000))
                .isPositive();
        assertThat(inbox.once("a", event, this::effect)).isTrue();
    }

    private void effect() {
        service.update("INSERT INTO effect VALUES (?)", event.id());
    }

    private long effects() {
        return owner.queryForObject("SELECT count(*) FROM effect WHERE event_id = ?", Long.class, event.id());
    }
}
