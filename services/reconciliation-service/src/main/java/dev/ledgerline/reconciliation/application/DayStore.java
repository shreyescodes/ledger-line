package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** The settlement days of each tenant. */
public interface DayStore {

    enum State {
        /** Also after a crash, until somebody goes on with it. */
        RUNNING,
        COMPLETED,
        FAILED
    }

    /**
     * A day.
     *
     * @param failure why the last attempt stopped; null unless it failed
     * @param file the PSP's file; null until it was checked
     * @param unresolvedPayments how many payments still had no outcome in the end; null until then
     */
    record Day(
            LocalDate date,
            State state,
            Instant startedAt,
            Instant finishedAt,
            String failure,
            FileFacts file,
            Integer unresolvedPayments) {}

    record FileFacts(String sha256, int lines) {}

    Optional<Day> find(TenantId tenant, LocalDate day);

    Optional<Day> first(TenantId tenant);

    Optional<Day> last(TenantId tenant);

    /** Newest first. */
    List<Day> latest(TenantId tenant, int limit);

    /** The day is running, from now on or again. */
    void start(TenantId tenant, LocalDate day, Instant now);

    void saveFile(TenantId tenant, LocalDate day, FileFacts file);

    void fail(TenantId tenant, LocalDate day, String failure);

    /**
     * Adds up the day and closes it.
     *
     * @throws RuntimeException if the sums don't work out, and then the day stays open
     */
    void complete(TenantId tenant, LocalDate day, int unresolvedPayments, Instant now);
}
