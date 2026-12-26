package dev.ledgerline.psp.domain;

/** What the PSP does for a payment (DOMAIN.md §7.1). */
public enum PaymentKind {
    /** Collects money from a bank account outside the tenant. */
    PAY_IN,
    /** Sends money to a bank account outside the tenant. */
    PAY_OUT,
    /** Only authorises: payer and payee are both accounts of the tenant. */
    ON_US
}
