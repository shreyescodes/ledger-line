package dev.ledgerline.ledger;

import dev.ledgerline.testsupport.token.TokenIssuer;
import java.util.UUID;

/** Tokens for the ledger's API. */
final class LedgerTokens {

    static final String[] SCOPES = {"ledger:read", "ledger:write"};

    private LedgerTokens() {}

    /** The value of an {@code Authorization} header for one tenant. */
    static String of(UUID tenant) {
        return TokenIssuer.shared()
                .token("ledger-service")
                .tenant(tenant)
                .scopes(SCOPES)
                .bearer();
    }
}
