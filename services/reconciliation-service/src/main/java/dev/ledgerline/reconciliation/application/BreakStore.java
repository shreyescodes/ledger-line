package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.BreakEvent;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Breaks and their audit trails. Every change comes with the event that explains it. */
public interface BreakStore {

    /**
     * Which breaks to list. A null field doesn't matter.
     *
     * @param after the last break of the previous page
     */
    record Filter(SettlementBreak.State state, Reason reason, LocalDate day, UUID after, int limit) {}

    void open(SettlementBreak found, BreakEvent event);

    /** Saves everything about it that can change. */
    void update(SettlementBreak changed, BreakEvent event);

    void addEvent(UUID breakId, BreakEvent event);

    Optional<SettlementBreak> find(TenantId tenant, UUID id);

    /** The same, and nobody else can change it until the transaction ends. */
    Optional<SettlementBreak> lock(TenantId tenant, UUID id);

    /** Open TIMING_DIFFs with these keys. */
    List<SettlementBreak> waiting(TenantId tenant, Collection<MatchKey> keys);

    /** Oldest first. */
    List<SettlementBreak> list(TenantId tenant, Filter filter);

    /** Oldest first. */
    List<BreakEvent> history(UUID breakId);
}
