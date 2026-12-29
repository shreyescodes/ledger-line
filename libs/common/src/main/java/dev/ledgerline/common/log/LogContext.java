package dev.ledgerline.common.log;

import java.util.List;
import java.util.Objects;
import org.slf4j.MDC;

/**
 * Names what a piece of work is about in every log line that is written during it, also in those of
 * libraries. So all lines about one payment can be found, whoever wrote them (ADR-0036).
 *
 * <p>Like {@link dev.ledgerline.common.tenant.TenantScope} it isn't handed on to other threads: work
 * given to an executor has to say again what it is about. The names must be the same everywhere,
 * which is why they are constants.
 *
 * <p>Only opaque ids belong here. Logs are read by more people than the database.
 */
public final class LogContext {

    /** Set by {@link dev.ledgerline.common.tenant.TenantScope}, so nobody else has to. */
    public static final String TENANT = "tenantId";

    public static final String PAYMENT = "paymentId";
    public static final String EVENT = "eventId";
    public static final String WEBHOOK = "webhookId";

    /** All of them, for whoever wants to pass them on, such as to a trace. */
    public static final List<String> FIELDS = List.of(TENANT, PAYMENT, EVENT, WEBHOOK);

    private LogContext() {}

    /** Runs {@code work} with {@code field} set to {@code value}, and returns its result. */
    public static <R, X extends Throwable> R call(
            String field, Object value, ScopedValue.CallableOp<? extends R, X> work) throws X {
        String before = MDC.get(field);
        MDC.put(field, Objects.requireNonNull(value, field).toString());
        try {
            return work.call();
        } finally {
            if (before == null) {
                MDC.remove(field);
            } else {
                MDC.put(field, before);
            }
        }
    }

    /** Like {@link #call}, for work without a result. */
    public static void run(String field, Object value, Runnable work) {
        LogContext.<Void, RuntimeException>call(field, value, () -> {
            work.run();
            return null;
        });
    }
}
