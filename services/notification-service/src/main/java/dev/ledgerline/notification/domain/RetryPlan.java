package dev.ledgerline.notification.domain;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.random.RandomGenerator;

/**
 * When a webhook that failed is sent again, and when we give up.
 *
 * @param pauses before the second attempt, before the third, and so on; after the last one we give up
 */
public record RetryPlan(List<Duration> pauses) {

    public RetryPlan {
        pauses = List.copyOf(pauses);
        if (pauses.stream().anyMatch(pause -> pause.isNegative() || pause.isZero())) {
            throw new IllegalArgumentException("pauses between attempts must be longer than nothing: " + pauses);
        }
    }

    /**
     * The pause before the next attempt; empty if there is none. It is up to a fifth longer than
     * planned. Otherwise webhooks that failed together would all come back together.
     *
     * @param failed how many attempts failed so far, at least 1
     * @param asked how long the receiver wants us to wait; we do, but never longer than the longest
     *     pause of the plan
     */
    public Optional<Duration> pause(int failed, Duration asked, RandomGenerator random) {
        if (failed > pauses.size()) {
            return Optional.empty();
        }
        Duration planned = pauses.get(failed - 1);
        Duration longest = pauses.stream().max(Duration::compareTo).orElseThrow();
        Duration wait = asked.compareTo(longest) > 0 ? longest : asked;
        long millis = Math.max(planned.toMillis(), wait.toMillis());
        return Optional.of(Duration.ofMillis(millis + random.nextLong(millis / 5 + 1)));
    }
}
