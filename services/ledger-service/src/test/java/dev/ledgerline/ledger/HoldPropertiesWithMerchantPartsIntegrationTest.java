package dev.ledgerline.ledger;

import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountType;
import org.springframework.beans.factory.annotation.Autowired;

/** Random holds and postings, with every merchant shared among four parts: the same oracle must still be right. */
@LedgerIntegrationTest
class HoldPropertiesWithMerchantPartsIntegrationTest extends HoldPropertiesIntegrationTest {

    @Autowired
    private LedgerService ledger;

    @Override
    Account opened(Books books, AccountType type) {
        Account account = super.opened(books, type);
        if (type == AccountType.MERCHANT) {
            ledger.shareAmongParts(books.tenant, account.id(), 4);
        }
        return account;
    }
}
