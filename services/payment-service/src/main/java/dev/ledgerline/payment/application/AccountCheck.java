package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.PaymentException.AccountNotAllowed;
import dev.ledgerline.payment.domain.TenantId;
import java.util.Set;
import java.util.UUID;

/**
 * Asks the ledger about an account before something is saved that refers to it. Don't call this with
 * a transaction open: the ledger may take seconds to answer.
 */
public final class AccountCheck {

    private final Ledger ledger;

    public AccountCheck(Ledger ledger) {
        this.ledger = ledger;
    }

    /**
     * Refuses an account that doesn't exist or is of another kind.
     *
     * @throws Ledger.Unavailable if the ledger can't be asked
     */
    public Ledger.AccountInfo require(TenantId tenant, UUID account, Set<AccountKind> allowed) {
        Ledger.AccountInfo info;
        try {
            info = ledger.account(tenant, account);
        } catch (Ledger.Refused e) {
            throw new AccountNotAllowed("there is no account " + account);
        }
        if (!allowed.contains(info.kind())) {
            throw new AccountNotAllowed("account " + account + " is a " + info.kind() + ", which can't be used here");
        }
        return info;
    }
}
