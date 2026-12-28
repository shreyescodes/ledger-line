package dev.ledgerline.reconciliation.application;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.reconciliation.application.DayStore.Day;
import dev.ledgerline.reconciliation.application.DayStore.State;
import dev.ledgerline.reconciliation.domain.ReconciliationException.DayNotOver;
import dev.ledgerline.reconciliation.domain.ReconciliationException.OutOfOrder;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Decides which day of which tenant is reconciled when. Days go strictly one after the other: what
 * one leaves open, the next one looks for (ADR-0025).
 */
public final class ReconciliationService {

    private static final Logger LOG = LoggerFactory.getLogger(ReconciliationService.class);

    private final DayStore days;
    private final Transactions transactions;
    private final TenantLock lock;
    private final DayRun run;
    private final Psp psp;
    private final Executor background;
    private final Clock clock;
    private final Traces traces;
    private final boolean requireClosedDays;

    /**
     * Wires the service.
     *
     * @param background runs what an operator asked for
     * @param requireClosedDays false only for demos and tests: what is booked on a day after it was
     *     reconciled is never compared
     */
    public ReconciliationService(
            DayStore days,
            Transactions transactions,
            TenantLock lock,
            DayRun run,
            Psp psp,
            Executor background,
            Clock clock,
            Traces traces,
            boolean requireClosedDays) {
        this.days = days;
        this.transactions = transactions;
        this.lock = lock;
        this.run = run;
        this.psp = psp;
        this.background = background;
        this.clock = clock;
        this.traces = traces;
        this.requireClosedDays = requireClosedDays;
    }

    /** Starts reconciling a day in the background, unless that is done or under way. */
    public void request(TenantId tenant, LocalDate day) {
        if (!isDue(tenant, day)) {
            return;
        }
        background.execute(() -> {
            try {
                var _ = reconcile(tenant, day);
            } catch (RuntimeException e) {
                LOG.error("Reconciling {} for tenant {} failed", day, tenant, e);
            }
        });
    }

    /**
     * Reconciles a day, or goes on where the last attempt stopped.
     *
     * @return whether the day is done; false if somebody else is working on this tenant
     * @throws RuntimeException if it had to stop. The day is FAILED then, and can be tried again
     */
    public boolean reconcile(TenantId tenant, LocalDate day) {
        return TenantScope.call(
                tenant.value(),
                () -> lock.whileHeld(tenant, () -> {
                    // Checked under the lock, because somebody else may just have done it.
                    if (isDue(tenant, day)) {
                        start(tenant, day);
                    }
                }));
    }

    private void start(TenantId tenant, LocalDate day) {
        traces.run(null, "reconciliation.day", () -> run(tenant, day));
    }

    private void run(TenantId tenant, LocalDate day) {
        save(() -> days.start(tenant, day, clock.instant()));
        try {
            run.run(tenant, day);
        } catch (RuntimeException e) {
            save(() -> days.fail(tenant, day, String.valueOf(e.getMessage())));
            throw e;
        }
    }

    /** Reconciles every day that is over and wasn't reconciled yet, for everybody who has files. */
    public void catchUp() {
        LocalDate yesterday = today().minusDays(1);
        for (TenantId tenant : psp.accounts(yesterday)) {
            try {
                TenantScope.run(tenant.value(), () -> catchUp(tenant, yesterday));
            } catch (RuntimeException e) {
                // One tenant's bad file mustn't hold up the others.
                LOG.error("Reconciling tenant {} stopped, trying again at the next run", tenant, e);
            }
        }
    }

    private void catchUp(TenantId tenant, LocalDate yesterday) {
        LocalDate day = next(tenant).orElse(yesterday);
        while (!day.isAfter(yesterday) && reconcile(tenant, day)) {
            day = day.plusDays(1);
        }
    }

    private boolean isDue(TenantId tenant, LocalDate day) {
        if (requireClosedDays && !day.isBefore(today())) {
            throw new DayNotOver(day);
        }
        if (days.find(tenant, day)
                .filter(known -> known.state() == State.COMPLETED)
                .isPresent()) {
            return false;
        }
        next(tenant).filter(next -> !next.equals(day)).ifPresent(next -> {
            throw new OutOfOrder(day, next);
        });
        return true;
    }

    /** Empty if the tenant is new here: then any day can be the first. */
    private Optional<LocalDate> next(TenantId tenant) {
        return days.last(tenant).map(ReconciliationService::next);
    }

    private static LocalDate next(Day last) {
        return last.state() == State.COMPLETED ? last.date().plusDays(1) : last.date();
    }

    private LocalDate today() {
        return LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private void save(Runnable change) {
        transactions.inTransaction(() -> {
            change.run();
            return null;
        });
    }
}
