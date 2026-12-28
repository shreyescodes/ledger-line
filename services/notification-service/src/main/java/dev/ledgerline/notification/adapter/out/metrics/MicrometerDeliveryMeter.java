package dev.ledgerline.notification.adapter.out.metrics;

import dev.ledgerline.notification.application.DeliveryMeter;
import dev.ledgerline.notification.domain.Answer;
import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.stereotype.Component;

/** No tenants or endpoints in the tags: there can be any number of them. */
@Component
class MicrometerDeliveryMeter implements DeliveryMeter {

    private static final String ACCEPTED = "accepted";
    private static final String GONE = "gone";
    private static final String REFUSED = "refused";
    private static final String NO_ANSWER = "no answer";

    private final MeterRegistry meters;
    private final Counter dead;

    MicrometerDeliveryMeter(MeterRegistry meters) {
        this.meters = meters;
        this.dead = Counter.builder("webhooks.dead")
                .description("Webhooks given up on after the last attempt")
                .register(meters);
        // From the start, at 0: Prometheus would miss the first failure otherwise (ADR-0037).
        for (String result : List.of(ACCEPTED, GONE, REFUSED, NO_ANSWER)) {
            var _ = attempts(result);
        }
    }

    @Override
    public void attempted(Answer answer, WebhookDelivery after) {
        String result = switch (answer) {
            case Answer.Accepted _ -> ACCEPTED;
            case Answer.Gone _ -> GONE;
            case Answer.Refused _ -> REFUSED;
            case Answer.NoAnswer _ -> NO_ANSWER;
        };
        attempts(result).increment();
        if (after.state() == State.DEAD) {
            dead.increment();
        }
    }

    private Counter attempts(String result) {
        return meters.counter("webhooks.attempts", "result", result);
    }
}
