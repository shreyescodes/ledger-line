package dev.ledgerline.fixture.adapter;

import dev.ledgerline.tenancy.EveryTenant;

public record ReadsAcrossTenants(EveryTenant everyTenant) {

    /** Belongs to the class around it, so it needs no entry of its own on a service's list. */
    public record Nested(EveryTenant everyTenant) {}
}
