package dev.ledgerline.payment.adapter.in.scheduling;

import dev.ledgerline.payment.application.RequestStore;
import dev.ledgerline.payment.application.WebhookEvents;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.IntUnaryOperator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes idempotency keys and webhook ids that nobody will send again. */
@Component
class CleanupJob {

    private static final int BATCH = 1_000;

    private final RequestStore requests;
    private final WebhookEvents webhooks;
    private final Clock clock;
    private final Duration keepRequests;
    private final Duration keepWebhooks;

    CleanupJob(
            RequestStore requests,
            WebhookEvents webhooks,
            Clock clock,
            @Value("${payment.api.idempotency-ttl}") Duration keepRequests,
            @Value("${payment.webhooks.remember-for}") Duration keepWebhooks) {
        this.requests = requests;
        this.webhooks = webhooks;
        this.clock = clock;
        this.keepRequests = keepRequests;
        this.keepWebhooks = keepWebhooks;
    }

    @Scheduled(fixedDelayString = "PT10M", initialDelayString = "PT1M")
    void deleteOld() {
        Instant now = clock.instant();
        inBatches(limit -> requests.deleteOlderThan(now.minus(keepRequests), limit));
        inBatches(limit -> webhooks.deleteOlderThan(now.minus(keepWebhooks), limit));
    }

    private static void inBatches(IntUnaryOperator delete) {
        while (delete.applyAsInt(BATCH) == BATCH) {
            // more to do
        }
    }
}
