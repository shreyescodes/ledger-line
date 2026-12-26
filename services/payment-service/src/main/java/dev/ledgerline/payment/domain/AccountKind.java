package dev.ledgerline.payment.domain;

/** The ledger's account types, as far as payments care. */
public enum AccountKind {
    CUSTOMER_WALLET,
    MERCHANT,
    /** An account of the tenant itself. No customer or merchant may pay from it or to it. */
    SYSTEM
}
