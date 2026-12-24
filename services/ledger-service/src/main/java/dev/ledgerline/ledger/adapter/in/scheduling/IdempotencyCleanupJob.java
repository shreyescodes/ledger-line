package dev.ledgerline.ledger.adapter.in.scheduling;

import dev.ledgerline.ledger.application.IdempotentRequests;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes idempotency keys past their time to live, in batches so no transaction gets long. */
@Component
class IdempotencyCleanupJob {

    private static final Logger LOG = LoggerFactory.getLogger(IdempotencyCleanupJob.class);
    private static final int BATCH = 1_000;

    private final IdempotentRequests requests;

    IdempotencyCleanupJob(IdempotentRequests requests) {
        this.requests = requests;
    }

    @Scheduled(fixedDelayString = "${ledger.idempotency.cleanup-interval:PT10M}", initialDelayString = "PT20S")
    void deleteExpiredKeys() {
        int total = 0;
        int deleted;
        do {
            deleted = requests.forgetExpired(BATCH);
            total += deleted;
        } while (deleted == BATCH);
        if (total > 0) {
            LOG.info("Deleted {} expired idempotency keys", total);
        }
    }
}
