package dev.ledgerline.payment;

import dev.ledgerline.testsupport.token.EndpointSecurityContractTest;
import java.util.Set;

@PaymentIntegrationTest
class EndpointSecurityIntegrationTest extends EndpointSecurityContractTest {

    @Override
    protected String[] scopes() {
        return Shop.SCOPES.clone();
    }

    /** The PSP signs its webhooks instead (ADR-0022). */
    @Override
    protected Set<String> openEndpoints() {
        return Set.of("POST /psp/webhooks");
    }
}
