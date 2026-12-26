package dev.ledgerline.reconciliation.domain;

import dev.ledgerline.common.money.Money;

/** What the PSP and the books both keep a record of, and which way its money goes (DOMAIN.md §8.1). */
public enum ItemType {
    PAY_IN(1),
    PAY_OUT(-1),
    /** Both sides are accounts of the tenant, so no money goes through the PSP. */
    ON_US(0),
    CHARGEBACK(-1),
    DISPUTE_FEE(-1),
    /** Only in the books: something moved PSP_CLEARING that is none of the above. */
    OTHER(0);

    private final int sign;

    ItemType(int sign) {
        this.sign = sign;
    }

    /** What a settlement line of this type adds to the PSP's payout. */
    Money effect(Money amount) {
        return Money.of(Math.multiplyExact(sign, amount.amount()), amount.currency());
    }

    /** Whether it is a payment, known by its payment id. */
    public boolean isPayment() {
        return this == PAY_IN || this == PAY_OUT || this == ON_US;
    }
}
