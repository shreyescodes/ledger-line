package dev.ledgerline.notification.domain;

import dev.ledgerline.notification.domain.Answer.Accepted;
import dev.ledgerline.notification.domain.Answer.Gone;
import dev.ledgerline.notification.domain.Answer.NoAnswer;
import dev.ledgerline.notification.domain.Answer.Refused;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * One event on its way to one endpoint.
 *
 * @param event goes along with every attempt, so the receiver can recognise a repeat
 * @param body exactly what is sent and signed
 * @param attempts how many it had since it was last put on its way; one that ended in a crash doesn't
 *     count
 * @param nextAttemptAt null once it is no longer pending
 * @param lastAnswer null before the first attempt
 */
public record WebhookDelivery(
        UUID id,
        UUID tenant,
        UUID endpoint,
        UUID event,
        String eventType,
        String body,
        Instant createdAt,
        State state,
        Instant stateSince,
        int attempts,
        Instant nextAttemptAt,
        String lastAnswer) {

    /** How far it got. */
    public enum State {
        PENDING,
        DELIVERED,
        /** Every attempt failed. It isn't sent again unless the merchant asks for it. */
        DEAD
    }

    /** A new delivery, due at once. */
    public static WebhookDelivery create(
            UUID id, UUID tenant, UUID endpoint, UUID event, String eventType, String body, Instant now) {
        return new WebhookDelivery(id, tenant, endpoint, event, eventType, body, now, State.PENDING, now, 0, now, null);
    }

    /** What becomes of it after an attempt. */
    public WebhookDelivery after(Answer answer, Instant now, RetryPlan plan, RandomGenerator random) {
        return switch (answer) {
            case Accepted accepted -> in(State.DELIVERED, now, attempts + 1, null, accepted.label());
            case Refused refused -> failed(refused, refused.retryAfter(), now, plan, random);
            case Gone gone -> failed(gone, Duration.ZERO, now, plan, random);
            case NoAnswer nothing -> failed(nothing, Duration.ZERO, now, plan, random);
        };
    }

    private WebhookDelivery failed(Answer answer, Duration asked, Instant now, RetryPlan plan, RandomGenerator random) {
        int failed = attempts + 1;
        Optional<Duration> pause = plan.pause(failed, asked, random);
        return pause.isPresent()
                ? new WebhookDelivery(
                        id,
                        tenant,
                        endpoint,
                        event,
                        eventType,
                        body,
                        createdAt,
                        State.PENDING,
                        stateSince,
                        failed,
                        now.plus(pause.get()),
                        answer.label())
                : in(State.DEAD, now, failed, null, answer.label());
    }

    /** Sends it again, with all its attempts. If it is still on its way, nothing changes. */
    public WebhookDelivery again(Instant now) {
        return state == State.PENDING ? this : in(State.PENDING, now, 0, now, lastAnswer);
    }

    private WebhookDelivery in(State next, Instant now, int newAttempts, Instant nextAttempt, String answer) {
        return new WebhookDelivery(
                id, tenant, endpoint, event, eventType, body, createdAt, next, now, newAttempts, nextAttempt, answer);
    }
}
