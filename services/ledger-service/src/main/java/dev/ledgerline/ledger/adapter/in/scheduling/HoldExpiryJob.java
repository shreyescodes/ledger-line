package dev.ledgerline.ledger.adapter.in.scheduling;

import dev.ledgerline.ledger.application.HoldService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Releases holds whose expiry has passed. A hold without an expiry is never touched (I15). */
@Component
class HoldExpiryJob {

    private static final Logger LOG = LoggerFactory.getLogger(HoldExpiryJob.class);
    private static final int BATCH = 500;

    private final HoldService holds;

    HoldExpiryJob(HoldService holds) {
        this.holds = holds;
    }

    @Scheduled(fixedDelayString = "${ledger.holds.expiry-interval:PT1M}", initialDelayString = "PT15S")
    void expireDueHolds() {
        int total = 0;
        int expired;
        do {
            expired = holds.expireDue(BATCH);
            total += expired;
        } while (expired == BATCH);
        if (total > 0) {
            LOG.info("Expired {} holds", total);
        }
    }
}
