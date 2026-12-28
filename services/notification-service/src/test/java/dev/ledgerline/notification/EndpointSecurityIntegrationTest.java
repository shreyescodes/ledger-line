package dev.ledgerline.notification;

import dev.ledgerline.testsupport.token.EndpointSecurityContractTest;

@NotificationIntegrationTest
class EndpointSecurityIntegrationTest extends EndpointSecurityContractTest {

    @Override
    protected String[] scopes() {
        return Merchant.SCOPES.clone();
    }
}
