package dev.ledgerline.reconciliation.domain;

import java.time.Instant;

/**
 * Something that happened to a break. Together they are its audit trail.
 *
 * @param actor an operator, or {@link SettlementBreak#JOB}
 * @param reason the break's reason from then on
 */
public record BreakEvent(Instant at, String actor, Kind kind, Reason reason, String note) {

    public enum Kind {
        OPENED,
        /** The other side didn't come in time, or came and differs. */
        RECLASSIFIED,
        NOTE,
        RESOLUTION_REQUESTED,
        /** The ledger said no, so the break is open again. */
        RESOLUTION_REFUSED,
        RESOLVED
    }
}
