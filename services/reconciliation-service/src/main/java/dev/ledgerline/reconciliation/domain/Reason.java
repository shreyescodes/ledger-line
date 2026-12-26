package dev.ledgerline.reconciliation.domain;

/** Why a settlement file and the books differ (DOMAIN.md §8.2). */
public enum Reason {
    /** Both have it, with different amounts. */
    AMOUNT_MISMATCH,
    /** Both have it, in different currencies. */
    CURRENCY_MISMATCH,
    /** Only the books have it, and it isn't just late. */
    MISSING_IN_PSP,
    /** Only the file has it, and it isn't just late. */
    MISSING_IN_LEDGER,
    /** Only one side has it so far. It resolves itself, or becomes one of the two above. */
    TIMING_DIFF,
    /** The PSP lists the same thing again. */
    DUPLICATE_IN_PSP
}
