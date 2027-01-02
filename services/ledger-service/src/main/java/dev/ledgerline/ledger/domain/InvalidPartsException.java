package dev.ledgerline.ledger.domain;

import java.io.Serial;

/** The account can't share its postings among parts in the way that was asked for (ADR-0048). */
public final class InvalidPartsException extends LedgerException {

    @Serial
    private static final long serialVersionUID = 1L;

    public InvalidPartsException(String message) {
        super(message);
    }
}
