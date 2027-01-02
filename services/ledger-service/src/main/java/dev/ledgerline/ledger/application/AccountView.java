package dev.ledgerline.ledger.application;

import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import java.util.List;

/**
 * An account with its current balance: ledger, held and available.
 *
 * @param balance of the whole account, if it has parts
 * @param parts the accounts that share its work, itself first; empty if it has no parts. Each has a
 *     statement of its own
 */
public record AccountView(Account account, AccountBalance balance, List<AccountId> parts) {

    public AccountView {
        parts = List.copyOf(parts);
    }
}
