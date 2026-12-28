package dev.ledgerline.notification.adapter.out.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class MicrometerDeliveryMeterTest {

    /** Prometheus only sees growth. A counter that appears with its first failure hides that failure. */
    @Test
    void everyResultIsThereBeforeItHappens() {
        SimpleMeterRegistry meters = new SimpleMeterRegistry();

        var _ = new MicrometerDeliveryMeter(meters);

        assertThat(meters.get("webhooks.attempts").counters())
                .allSatisfy(counter -> assertThat(counter.count()).isZero())
                .extracting(counter -> counter.getId().getTag("result"))
                .containsExactlyInAnyOrder("accepted", "refused", "gone", "no answer");
        assertThat(meters.get("webhooks.dead").counters())
                .singleElement()
                .extracting(Counter::count)
                .isEqualTo(0.0);
    }
}
