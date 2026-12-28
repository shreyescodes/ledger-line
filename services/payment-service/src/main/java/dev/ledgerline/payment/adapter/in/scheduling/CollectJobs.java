package dev.ledgerline.payment.adapter.in.scheduling;

import dev.ledgerline.payment.application.CollectService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Closes collect requests that nobody answered in time. Every instance runs this; row locks keep them apart. */
@Component
class CollectJobs {

    private static final int BATCH = 500;

    private final CollectService collects;

    CollectJobs(CollectService collects) {
        this.collects = collects;
    }

    @Scheduled(fixedDelayString = "${payment.collect.poll-interval}")
    void expireOverdue() {
        var _ = collects.expireOverdue(BATCH);
    }
}
