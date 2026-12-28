package dev.ledgerline.notification.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

class RetryPlanTest {

    private static final RandomGenerator NO_JITTER = () -> 0;

    private final RetryPlan plan =
            new RetryPlan(List.of(Duration.ofSeconds(5), Duration.ofMinutes(5), Duration.ofHours(1)));

    @Test
    void followsThePlanAndThenGivesUp() {
        assertThat(plan.pause(1, Duration.ZERO, NO_JITTER)).contains(Duration.ofSeconds(5));
        assertThat(plan.pause(2, Duration.ZERO, NO_JITTER)).contains(Duration.ofMinutes(5));
        assertThat(plan.pause(3, Duration.ZERO, NO_JITTER)).contains(Duration.ofHours(1));
        assertThat(plan.pause(4, Duration.ZERO, NO_JITTER)).isEmpty();
        assertThat(plan.pause(4, Duration.ofMinutes(1), NO_JITTER))
                .as("a receiver can't ask for more attempts")
                .isEmpty();
    }

    @Test
    void waitsLongerIfTheReceiverAsksForIt() {
        assertThat(plan.pause(1, Duration.ofMinutes(2), NO_JITTER)).contains(Duration.ofMinutes(2));
        assertThat(plan.pause(2, Duration.ofMinutes(2), NO_JITTER))
                .as("but not shorter")
                .contains(Duration.ofMinutes(5));
        assertThat(plan.pause(1, Duration.ofDays(365), NO_JITTER))
                .as("and not forever")
                .contains(Duration.ofHours(1));
    }

    @Test
    void addsUpToAFifthSoThatNotAllComeBackAtOnce() {
        RandomGenerator random = new Random(7);
        List<Duration> pauses = java.util.stream.Stream.generate(
                        () -> plan.pause(2, Duration.ZERO, random).orElseThrow())
                .limit(1_000)
                .toList();

        assertThat(pauses)
                .allMatch(pause ->
                        pause.compareTo(Duration.ofMinutes(5)) >= 0 && pause.compareTo(Duration.ofMinutes(6)) <= 0);
        assertThat(pauses).anyMatch(pause -> pause.compareTo(Duration.ofSeconds(310)) < 0);
        assertThat(pauses).anyMatch(pause -> pause.compareTo(Duration.ofSeconds(350)) > 0);
    }

    @Test
    void aPauseOfNothingIsAMistake() {
        assertThatThrownBy(() -> new RetryPlan(List.of(Duration.ZERO))).isInstanceOf(IllegalArgumentException.class);
    }
}
