package dev.ledgerline.ledger;

import dev.ledgerline.testsupport.token.EndpointSecurityContractTest;

@LedgerIntegrationTest
class EndpointSecurityIntegrationTest extends EndpointSecurityContractTest {

    @Override
    protected String[] scopes() {
        return LedgerTokens.SCOPES.clone();
    }
}
