package dev.ledgerline.ledger.domain;

/**
 * The hold state machine (DOMAIN.md §6). A hold starts ACTIVE and moves exactly once, to one of
 * the three terminal states.
 */
public enum HoldStatus {
    ACTIVE,
    /** A posted transaction took the money. */
    CAPTURED,
    /** Released on purpose, without entries. */
    VOIDED,
    /** Released because its time ran out, without entries. */
    EXPIRED;

    public boolean canMoveTo(HoldStatus next) {
        return this == ACTIVE && next != ACTIVE;
    }
}
