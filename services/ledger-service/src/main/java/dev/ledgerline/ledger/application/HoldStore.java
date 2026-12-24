package dev.ledgerline.ledger.application;

import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldId;
import dev.ledgerline.ledger.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Holds. Every lookup is scoped to one tenant, except the search for holds that are due. */
public interface HoldStore {

    void insert(Hold hold);

    Optional<Hold> find(TenantId tenant, HoldId hold);

    /**
     * Reads a hold and locks its row until the transaction ends, so only one caller can resolve it.
     * Always lock the hold before any balance: that fixed order rules out deadlocks.
     */
    Optional<Hold> lock(TenantId tenant, HoldId hold);

    /** Stores the state a hold moved to: status, time and capturing transaction. */
    void saveResolution(Hold resolved);

    /** ACTIVE holds whose expiry has passed, oldest first. Nothing is locked. */
    List<DueHold> due(Instant now, int limit);

    record DueHold(TenantId tenant, HoldId hold) {}
}
