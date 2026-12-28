package dev.ledgerline.notification.adapter.in.scheduling;

import dev.ledgerline.notification.application.DeliveryDispatcher;
import dev.ledgerline.notification.application.DeliveryStore;
import java.time.Clock;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends webhooks that are due and forgets old ones. Every instance runs this; row locks keep them apart. */
@Component
class DeliveryJobs {

    private static final int BATCH = 1_000;

    private final DeliveryDispatcher dispatcher;
    private final DeliveryStore deliveries;
    private final Clock clock;
    private final Duration keep;

    DeliveryJobs(
            DeliveryDispatcher dispatcher,
            DeliveryStore deliveries,
            Clock clock,
            @Value("${notification.webhooks.keep}") Duration keep) {
        this.dispatcher = dispatcher;
        this.deliveries = deliveries;
        this.clock = clock;
        this.keep = keep;
    }

    @Scheduled(fixedDelayString = "${notification.webhooks.poll-interval}")
    void sendDue() {
        dispatcher.sendDue();
    }

    @Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT1M")
    void forgetOld() {
        while (deliveries.forget(clock.instant().minus(keep), BATCH) == BATCH) {
            // more to do
        }
    }
}
