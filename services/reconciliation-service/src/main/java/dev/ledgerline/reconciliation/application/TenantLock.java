package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.TenantId;

/** Lets one run at a time work on a tenant, however many instances of this service there are. */
public interface TenantLock {

    /**
     * Does the work, unless somebody else is working on this tenant. A process that dies lets go of
     * its locks.
     *
     * @return whether the work was done
     */
    boolean whileHeld(TenantId tenant, Runnable work);
}
