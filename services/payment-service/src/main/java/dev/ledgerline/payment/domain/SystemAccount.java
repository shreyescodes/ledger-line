package dev.ledgerline.payment.domain;

/** The tenant's own accounts that payments post to. There is one of each per currency. */
public enum SystemAccount {
    /** What the PSP owes the tenant. */
    PSP_CLEARING,
    FEE_REVENUE
}
