package dev.ledgerline.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.notification.domain.Answer.Accepted;
import dev.ledgerline.notification.domain.Answer.Gone;
import dev.ledgerline.notification.domain.Answer.NoAnswer;
import dev.ledgerline.notification.domain.Answer.Refused;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WebhookDeliveryTest {

    private static final Instant NOW = Instant.parse("2026-12-28T09:30:00Z");
    private static final RetryPlan TWO_RETRIES = new RetryPlan(List.of(Duration.ofSeconds(5), Duration.ofMinutes(5)));

    private final WebhookDelivery fresh = WebhookDelivery.create(
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            "payment.completed",
            "{}",
            NOW.minusSeconds(60));

    @Test
    void isDueAtOnce() {
        assertThat(fresh.state()).isEqualTo(State.PENDING);
        assertThat(fresh.nextAttemptAt()).isEqualTo(fresh.createdAt());
    }

    @Test
    void isDoneWhenTheReceiverHasIt() {
        WebhookDelivery done = after(fresh, new Accepted(200));

        assertThat(done.state()).isEqualTo(State.DELIVERED);
        assertThat(done.stateSince()).isEqualTo(NOW);
        assertThat(done.attempts()).isEqualTo(1);
        assertThat(done.nextAttemptAt()).isNull();
        assertThat(done.lastAnswer()).isEqualTo("200");
    }

    @Test
    void isTriedAgainLaterAndGivenUpInTheEnd() {
        WebhookDelivery once = after(fresh, new NoAnswer("timeout"));
        assertThat(once.state()).isEqualTo(State.PENDING);
        assertThat(once.nextAttemptAt()).isEqualTo(NOW.plusSeconds(5));
        assertThat(once.lastAnswer()).isEqualTo("timeout");

        WebhookDelivery twice = after(once, new Refused(503, Duration.ofMinutes(4)));
        assertThat(twice.nextAttemptAt()).isEqualTo(NOW.plusSeconds(300));

        WebhookDelivery dead = after(twice, new Gone());
        assertThat(dead.state()).isEqualTo(State.DEAD);
        assertThat(dead.attempts()).isEqualTo(3);
        assertThat(dead.nextAttemptAt()).isNull();
        assertThat(dead.lastAnswer()).isEqualTo("410");
    }

    @Test
    void goesOutAgainWithTheSameEventAndAllItsAttempts() {
        WebhookDelivery delivered = after(fresh, new Accepted(204));

        WebhookDelivery again = delivered.again(NOW);

        assertThat(again.state()).isEqualTo(State.PENDING);
        assertThat(again.attempts()).isZero();
        assertThat(again.nextAttemptAt()).isEqualTo(NOW);
        assertThat(again.event()).isEqualTo(fresh.event());
        assertThat(again.body()).isEqualTo(fresh.body());
        assertThat(again.again(NOW.plusSeconds(1)))
                .as("still on its way, so asking again changes nothing")
                .isSameAs(again);
    }

    private static WebhookDelivery after(WebhookDelivery delivery, Answer answer) {
        return delivery.after(answer, NOW, TWO_RETRIES, () -> 0);
    }
}
