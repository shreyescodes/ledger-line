package dev.ledgerline.payment.domain;

/** What a payment is for, and so which accounts it needs (DOMAIN.md §7.1). */
public enum PaymentType {
    /** From the customer's bank into their wallet. */
    TOP_UP,
    /** From one wallet to another. */
    P2P,
    /** To a merchant, from a wallet or from a bank account outside. */
    PAYMENT,
    /** From a merchant back to whoever paid. */
    REFUND,
    /** To a bank account outside. */
    PAYOUT;

    /** Whether a payment of this type can have an account in the ledger at each end, or can do without. */
    public boolean allows(boolean payerAccount, boolean payeeAccount) {
        return switch (this) {
            case TOP_UP -> !payerAccount && payeeAccount;
            case P2P -> payerAccount && payeeAccount;
            case PAYMENT -> payeeAccount;
            case REFUND -> payerAccount;
            case PAYOUT -> payerAccount && !payeeAccount;
        };
    }

    public boolean allowsPayer(AccountKind kind) {
        return switch (this) {
            case TOP_UP -> false;
            case P2P, PAYMENT -> kind == AccountKind.CUSTOMER_WALLET;
            case REFUND -> kind == AccountKind.MERCHANT;
            case PAYOUT -> kind == AccountKind.CUSTOMER_WALLET || kind == AccountKind.MERCHANT;
        };
    }

    public boolean allowsPayee(AccountKind kind) {
        return switch (this) {
            case TOP_UP, P2P, REFUND -> kind == AccountKind.CUSTOMER_WALLET;
            case PAYMENT -> kind == AccountKind.MERCHANT;
            case PAYOUT -> false;
        };
    }
}
