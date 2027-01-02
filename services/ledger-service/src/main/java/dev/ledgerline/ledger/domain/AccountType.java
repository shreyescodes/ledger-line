package dev.ledgerline.ledger.domain;

/** The account types of DOMAIN.md §4.1. The non-negative flag belongs to the type and is absolute. */
public enum AccountType {
    CUSTOMER_WALLET(Category.LIABILITY, true),
    MERCHANT(Category.LIABILITY, false),
    PSP_CLEARING(Category.ASSET, false),
    SETTLEMENT_BANK(Category.ASSET, false),
    FEE_REVENUE(Category.REVENUE, false),
    SUSPENSE(Category.LIABILITY, false),
    WRITE_OFF(Category.EXPENSE, false);

    private final Category category;
    private final boolean nonNegative;

    AccountType(Category category, boolean nonNegative) {
        this.category = category;
        this.nonNegative = nonNegative;
    }

    public Category category() {
        return category;
    }

    public boolean nonNegative() {
        return nonNegative;
    }

    /** Acme's own accounts, of which a tenant has one per currency. Holders have the others. */
    public boolean system() {
        return this != CUSTOMER_WALLET && this != MERCHANT;
    }

    /**
     * Whether the account can have parts that share the work (ADR-0047, ADR-0048). Only where a posting
     * doesn't depend on the balance: it has no lower limit and doesn't have to come back to zero.
     */
    public boolean canHaveParts() {
        return this == FEE_REVENUE || this == MERCHANT;
    }

    public int normalSign() {
        return category.normalSign();
    }
}
