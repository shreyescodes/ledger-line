package dev.ledgerline.ledger.domain;

import java.io.Serial;

/** No such hold in this tenant's books. Holds of other tenants are reported the same way. */
public final class UnknownHoldException extends LedgerException {

    @Serial
    private static final long serialVersionUID = 1L;

    public UnknownHoldException(HoldId hold) {
        super("no hold " + hold + " in this tenant's books");
    }
}
