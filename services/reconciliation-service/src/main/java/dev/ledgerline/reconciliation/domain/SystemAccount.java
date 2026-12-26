package dev.ledgerline.reconciliation.domain;

/** The tenant's own accounts that reconciliation posts to (DOMAIN.md §4.1). */
public enum SystemAccount {
    /** What the PSP owes the tenant. */
    PSP_CLEARING,
    /** The bank account the PSP pays into. */
    SETTLEMENT_BANK,
    /** What nobody can explain yet. */
    SUSPENSE,
    /** Losses the tenant accepts. */
    WRITE_OFF
}
