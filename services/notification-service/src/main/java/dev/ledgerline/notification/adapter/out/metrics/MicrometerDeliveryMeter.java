package dev.ledgerline.notification.adapter.out.metrics;

import dev.ledgerline.notification.application.DeliveryMeter;
import dev.ledgerline.notification.domain.Answer;
import dev.ledgerline.notification.domain.WebhookDelivery;
import dev.ledgerline.notification.domain.WebhookDelivery.State;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** No tenants or endpoints in the tags: there can be any number of them. */
@Component
class MicrometerDeliveryMeter implements DeliveryMeter {

    private final MeterRegistry meters;
    private final Counter dead;

    MicrometerDeliveryMeter(MeterRegistry meters) {
        this.meters = meters;
        this.dead = Counter.builder("webhooks.dead")
                .description("Webhooks given up on after the last attempt")
                .register(meters);
    }

    @Override
    public void attempted(Answer answer, WebhookDelivery after) {
        String result = switch (answer) {
            case Answer.Accepted _ -> "accepted";
            case Answer.Gone _ -> "gone";
            case Answer.Refused _ -> "refused";
            case Answer.NoAnswer _ -> "no answer";
        };
        meters.counter("webhooks.attempts", "result", result).increment();
        if (after.state() == State.DEAD) {
            dead.increment();
        }
    }
}
