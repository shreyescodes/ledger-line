package dev.ledgerline.reconciliation.domain;

/** Whether the books may still get the transaction for a line they don't have. */
public enum Outlook {
    COMING,
    NOT_COMING
}
