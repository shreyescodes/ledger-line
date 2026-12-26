package dev.ledgerline.psp.domain;

import dev.ledgerline.common.money.CurrencyCode;
import java.util.UUID;

/**
 * A mistake to plant in a settlement file.
 *
 * @param paymentId whose line to change; null for the first one that is still right
 * @param type which kind of line; null for any
 * @param amount the wrong amount, or the amount of the extra payment; null for a default
 * @param currency the wrong currency, or that of the extra payment; null for a default
 */
public record Discrepancy(Reason reason, UUID paymentId, LineType type, Long amount, CurrencyCode currency) {

    /** Named after what reconciliation should find. */
    public enum Reason {
        AMOUNT_MISMATCH,
        CURRENCY_MISMATCH,
        /** The line is left out, and never comes. */
        MISSING_IN_PSP,
        /** An extra pay-in that the client was never told about. */
        MISSING_IN_LEDGER,
        /** The line comes one day late. */
        TIMING_DIFF,
        /** The line is there twice. */
        DUPLICATE_IN_PSP
    }
}
