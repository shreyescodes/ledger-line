package dev.ledgerline.ledger.domain;

import java.io.Serial;

/** The hold was already captured, voided or expired. A hold is resolved exactly once (I13). */
public final class HoldNotActiveException extends LedgerException {

    @Serial
    private static final long serialVersionUID = 1L;

    public HoldNotActiveException(HoldId hold, HoldStatus status) {
        super("hold " + hold + " is already " + status);
    }
}
