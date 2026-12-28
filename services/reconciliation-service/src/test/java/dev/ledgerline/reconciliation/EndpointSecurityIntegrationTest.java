package dev.ledgerline.reconciliation;

import dev.ledgerline.testsupport.token.EndpointSecurityContractTest;

@ReconciliationIntegrationTest
class EndpointSecurityIntegrationTest extends EndpointSecurityContractTest {

    @Override
    protected String[] scopes() {
        return Ops.SCOPES.clone();
    }
}
