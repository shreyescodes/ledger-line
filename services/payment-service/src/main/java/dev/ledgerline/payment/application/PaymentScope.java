package dev.ledgerline.payment.application;

import dev.ledgerline.common.log.LogContext;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.payment.domain.PaymentId;
import dev.ledgerline.payment.domain.TenantId;
import java.util.function.Supplier;

/**
 * Where work on one payment happens: the database sees only its tenant's rows, and every log line
 * names both. To be opened wherever such work begins, on whichever thread.
 */
final class PaymentScope {

    private PaymentScope() {}

    static void run(TenantId tenant, PaymentId payment, Runnable work) {
        TenantScope.run(tenant.value(), () -> LogContext.run(LogContext.PAYMENT, payment, work));
    }

    static <T> T call(TenantId tenant, PaymentId payment, Supplier<T> work) {
        return TenantScope.<T, RuntimeException>call(
                tenant.value(), () -> LogContext.call(LogContext.PAYMENT, payment, work::get));
    }
}
