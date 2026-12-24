package dev.ledgerline.ledger.domain;

import dev.ledgerline.common.money.CurrencyCode;
import java.io.Serial;

/** A tenant has one of each system account per currency, and this one is already there. */
public final class SystemAccountExistsException extends LedgerException {

    @Serial
    private static final long serialVersionUID = 1L;

    public SystemAccountExistsException(AccountType type, CurrencyCode currency) {
        super("there is already a " + type + " account in " + currency);
    }
}
