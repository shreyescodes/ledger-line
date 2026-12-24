package dev.ledgerline.ledger.application;

import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountBalance;

/** An account with its current balance: ledger, held and available. */
public record AccountView(Account account, AccountBalance balance) {}
