package dev.ledgerline.common.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

class ReadingTest {

    private static final Instant START = Instant.parse("2026-12-28T19:39:12Z");

    private Instant now = START;

    private final Reading<Integer> reading =
            new Reading<>(((InstantSource) () -> now).withZone(ZoneOffset.UTC), Duration.ofMinutes(1));

    @Test
    void nothingIsKnownBeforeTheFirstTime() {
        assertThat(number()).isNaN();
    }

    @Test
    void aValueIsKnownUntilItIsTooOld() {
        reading.take(() -> 7);
        assertThat(number()).isEqualTo(7);

        now = START.plusSeconds(60);
        assertThat(number()).isEqualTo(7);

        now = START.plusSeconds(61);
        assertThat(number()).as("the job hangs, or doesn't run any more").isNaN();

        reading.take(() -> 8);
        assertThat(number()).isEqualTo(8);
    }

    @Test
    void afterAFailureNothingIsKnown() {
        reading.take(() -> 7);

        assertThatThrownBy(() -> reading.take(() -> {
                    throw new IllegalStateException("the database is down");
                }))
                .hasMessage("the database is down");

        assertThat(number()).isNaN();
    }

    /** As with a lock on a table: the query neither answers nor fails. */
    @Test
    void aJobThatHangsDoesNotKeepTheOldValueAlive() throws InterruptedException {
        reading.take(() -> 7);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch released = new CountDownLatch(1);
        Thread job = Thread.ofVirtual()
                .start(() -> reading.take(() -> {
                    started.countDown();
                    try {
                        released.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    return 9;
                }));
        started.await();
        assertThat(number()).as("still fresh").isEqualTo(7);

        now = START.plusSeconds(90);
        assertThat(number()).isNaN();

        released.countDown();
        job.join();
        assertThat(number()).isEqualTo(9);
    }

    private double number() {
        return reading.number(Integer::doubleValue);
    }
}
