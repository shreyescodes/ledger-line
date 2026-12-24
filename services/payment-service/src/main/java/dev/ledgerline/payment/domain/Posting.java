package dev.ledgerline.payment.domain;

import dev.ledgerline.common.money.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * The ledger transaction that belongs to a payment or a chargeback (DOMAIN.md §11).
 *
 * @param type the ledger's transaction type
 */
public record Posting(String type, String reference, List<Line> lines) {

    public enum Side {
        DEBIT,
        CREDIT
    }

    public record Line(UUID account, Side side, Money amount) {}

    public Posting {
        lines = List.copyOf(lines);
    }

    /**
     * The entries of a successful payment. Money that comes from or goes outside passes through
     * PSP_CLEARING.
     *
     * @param accounts finds the tenant's own accounts
     */
    public static Posting of(PaymentTerms terms, Function<SystemAccount, UUID> accounts) {
        List<Line> lines = new ArrayList<>();
        UUID from = terms.payer() == null ? accounts.apply(SystemAccount.PSP_CLEARING) : terms.payer();
        UUID to = terms.payee() == null ? accounts.apply(SystemAccount.PSP_CLEARING) : terms.payee();
        lines.add(new Line(from, Side.DEBIT, terms.amount()));
        lines.add(new Line(to, Side.CREDIT, terms.amount().minus(terms.fee())));
        // The ledger has no entries of zero, and 2% of a very small payment rounds to that.
        if (terms.fee().isPositive()) {
            lines.add(new Line(accounts.apply(SystemAccount.FEE_REVENUE), Side.CREDIT, terms.fee()));
        }
        return new Posting(ledgerType(terms.type()), terms.id().toString(), lines);
    }

    /** Takes a charged-back payment out of the merchant's balance, even below zero. */
    public static Posting chargeback(Chargeback chargeback, UUID merchant, UUID clearing) {
        return forced("CHARGEBACK", chargeback, merchant, clearing, chargeback.amount());
    }

    /** Passes the PSP's fee for the dispute on to the merchant. */
    public static Posting disputeFee(Chargeback chargeback, UUID merchant, UUID clearing) {
        return forced("DISPUTE_FEE", chargeback, merchant, clearing, chargeback.fee());
    }

    private static Posting forced(String type, Chargeback chargeback, UUID merchant, UUID clearing, Money amount) {
        return new Posting(
                type,
                chargeback.id().toString(),
                List.of(new Line(merchant, Side.DEBIT, amount), new Line(clearing, Side.CREDIT, amount)));
    }

    private static String ledgerType(PaymentType type) {
        return switch (type) {
            case TOP_UP -> "TOP_UP";
            case P2P -> "TRANSFER";
            case PAYMENT -> "PAYMENT";
            case REFUND -> "REFUND";
            case PAYOUT -> "PAYOUT";
        };
    }
}
