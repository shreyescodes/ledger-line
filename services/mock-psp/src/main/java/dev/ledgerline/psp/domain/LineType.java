package dev.ledgerline.psp.domain;

/** What a line of a settlement file is about, and which way its money goes (DOMAIN.md §8.1). */
public enum LineType {
    PAY_IN(1),
    PAY_OUT(-1),
    /** Both sides are accounts of the tenant, so no money goes through the PSP. */
    ON_US(0),
    CHARGEBACK(-1),
    DISPUTE_FEE(-1);

    private final int sign;

    LineType(int sign) {
        this.sign = sign;
    }

    /** What the line adds to the payout to the tenant. */
    public long netEffect(long amount) {
        return Math.multiplyExact(sign, amount);
    }

    public static LineType of(PaymentKind kind) {
        return switch (kind) {
            case PAY_IN -> PAY_IN;
            case PAY_OUT -> PAY_OUT;
            case ON_US -> ON_US;
        };
    }
}
