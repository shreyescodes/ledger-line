package dev.ledgerline.messaging.config;

import dev.ledgerline.messaging.inbox.Inbox;
import java.time.Clock;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/** Forgets events that are too old to come back, in batches so no transaction gets long. */
class InboxCleanupJob {

    private static final Logger LOG = LoggerFactory.getLogger(InboxCleanupJob.class);
    private static final int BATCH = 1_000;

    private final Inbox inbox;
    private final Clock clock;
    private final InboxProperties properties;

    InboxCleanupJob(Inbox inbox, Clock clock, InboxProperties properties) {
        this.inbox = inbox;
        this.clock = clock;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${messaging.inbox.cleanup-interval:PT1H}", initialDelayString = "PT1M")
    void forgetOldEvents() {
        Instant cutoff = Instant.now(clock).minus(properties.retention());
        int total = 0;
        int forgotten;
        do {
            forgotten = inbox.forget(cutoff, BATCH);
            total += forgotten;
        } while (forgotten == BATCH);
        if (total > 0) {
            LOG.info("Forgot {} handled events", total);
        }
    }
}
