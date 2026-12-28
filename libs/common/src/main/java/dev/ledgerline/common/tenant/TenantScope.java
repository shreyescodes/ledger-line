package dev.ledgerline.common.tenant;

import dev.ledgerline.common.log.LogContext;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Which tenant the current piece of work is for (invariant I9, ADR-0028). It is bound once, at the
 * edge: where a request, an event or a queued job comes in. Every database connection used inside
 * the scope can then only see that tenant's rows.
 *
 * <p>It is a {@link ScopedValue}, not a {@code ThreadLocal}: the binding ends with the block, so it
 * can't leak into the next request on a pooled thread. It isn't handed on to other threads either.
 * Work given to an executor has no tenant until someone binds one, and the database refuses it.
 *
 * <p>All log lines written in the scope name the tenant (see {@link LogContext}).
 */
public final class TenantScope {

    private static final ScopedValue<UUID> CURRENT = ScopedValue.newInstance();

    private TenantScope() {}

    /**
     * Runs {@code work} for {@code tenant} and returns its result.
     *
     * @throws IllegalStateException inside another tenant's scope: one piece of work is for one
     *     tenant, so a switch halfway is a bug
     */
    public static <R, X extends Throwable> R call(UUID tenant, ScopedValue.CallableOp<? extends R, X> work) throws X {
        refuseToSwitch(tenant);
        return LogContext.call(
                LogContext.TENANT,
                tenant,
                () -> ScopedValue.where(CURRENT, tenant).call(work));
    }

    /** Like {@link #call}, for work without a result. */
    public static void run(UUID tenant, Runnable work) {
        refuseToSwitch(tenant);
        LogContext.run(
                LogContext.TENANT,
                tenant,
                () -> ScopedValue.where(CURRENT, tenant).run(work));
    }

    /** The tenant in scope; empty outside any scope. */
    public static Optional<UUID> current() {
        return CURRENT.isBound() ? Optional.of(CURRENT.get()) : Optional.empty();
    }

    private static void refuseToSwitch(UUID tenant) {
        Objects.requireNonNull(tenant, "tenant");
        if (CURRENT.isBound() && !CURRENT.get().equals(tenant)) {
            throw new IllegalStateException(
                    "already working for tenant " + CURRENT.get() + ", can't switch to " + tenant);
        }
    }
}
