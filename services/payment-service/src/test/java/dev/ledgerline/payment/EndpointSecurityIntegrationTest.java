package dev.ledgerline.payment;

import dev.ledgerline.testsupport.token.EndpointSecurityContractTest;
import java.util.Set;

@PaymentIntegrationTest
class EndpointSecurityIntegrationTest extends EndpointSecurityContractTest {

    @Override
    protected String[] scopes() {
        return new String[] {
            "payments:read", "payments:write", "payments:settle", "ops:monitor", "ops:chaos", "tenants:act"
        };
    }

    @Override
    protected Set<String> operatorEndpoints() {
        return Set.of("GET /v1/ops/features", "GET /v1/ops/metrics", "GET /v1/ops/chaos", "PUT /v1/ops/chaos");
    }

    /** The PSP signs its webhooks instead (ADR-0022). */
    @Override
    protected Set<String> openEndpoints() {
        return Set.of("POST /psp/webhooks");
    }
}
