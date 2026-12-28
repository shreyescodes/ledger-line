package dev.ledgerline.payment.application;

import dev.ledgerline.payment.domain.CollectId;
import dev.ledgerline.payment.domain.CollectRequest;
import dev.ledgerline.payment.domain.TenantId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Collect requests, open and decided. */
public interface CollectStore {

    void insert(CollectRequest request);

    Optional<CollectRequest> find(TenantId tenant, CollectId id);

    /** Reads a request and keeps anyone else from deciding it until the transaction ends. */
    Optional<CollectRequest> lock(TenantId tenant, CollectId id);

    /** Saves the status. Nothing else about a request can change. */
    void saveStatus(CollectRequest request);

    /**
     * What this account's holder can still decide, by id, which is oldest first.
     *
     * @param after where the previous page ended; null for the first one
     */
    List<CollectRequest> open(TenantId tenant, UUID payer, Instant now, CollectId after, int limit);

    /** Requests of all tenants whose time is up but that aren't saved as expired yet. Longest overdue first. */
    List<Overdue> overdue(Instant now, int limit);

    record Overdue(TenantId tenant, CollectId id) {}
}
