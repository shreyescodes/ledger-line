package dev.ledgerline.reconciliation.adapter.in.scheduling;

import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.application.Unavailable;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** What happens without anybody asking. Every instance runs these; locks and keys keep them apart. */
@Component
class ReconciliationJobs {

    private static final Logger LOG = LoggerFactory.getLogger(ReconciliationJobs.class);

    private final ReconciliationService reconciliation;
    private final BreakService breaks;
    private final Duration resolutionInterval;

    ReconciliationJobs(
            ReconciliationService reconciliation,
            BreakService breaks,
            @Value("${reconciliation.resolution-interval}") Duration resolutionInterval) {
        this.reconciliation = reconciliation;
        this.breaks = breaks;
        this.resolutionInterval = resolutionInterval;
    }

    @Scheduled(cron = "${reconciliation.schedule}", zone = "UTC")
    void catchUp() {
        try {
            reconciliation.catchUp();
        } catch (Unavailable e) {
            LOG.warn("Nothing is reconciled for now: {}", e.getMessage());
        }
    }

    /** Leaves out the newest ones: the request that made them is probably still at it. */
    @Scheduled(fixedDelayString = "${reconciliation.resolution-interval}")
    void finishResolutions() {
        breaks.finishResolutions(resolutionInterval);
    }
}
