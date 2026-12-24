package dev.ledgerline.ledger.domain;

import java.io.Serial;

/** A hold or capture that makes no sense: a past expiry, or a capture outside what was held. */
public final class InvalidHoldException extends LedgerException {

    @Serial
    private static final long serialVersionUID = 1L;

    public InvalidHoldException(String message) {
        super(message);
    }
}
