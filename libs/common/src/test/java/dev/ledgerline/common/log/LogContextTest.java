package dev.ledgerline.common.log;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.tenant.TenantScope;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class LogContextTest {

    @Test
    void theFieldIsSetForExactlyTheBlock() {
        String inside = LogContext.call(LogContext.PAYMENT, 7, () -> MDC.get("paymentId"));

        assertThat(inside).isEqualTo("7");
        assertThat(MDC.get("paymentId")).isNull();
    }

    @Test
    void anInnerBlockGivesTheOuterOneItsValueBack() {
        LogContext.run(LogContext.PAYMENT, "outer", () -> {
            LogContext.run(
                    LogContext.PAYMENT,
                    "inner",
                    () -> assertThat(MDC.get("paymentId")).isEqualTo("inner"));

            assertThat(MDC.get("paymentId")).isEqualTo("outer");
        });
    }

    @Test
    void theFieldIsGoneWhenTheWorkFails() {
        assertThatThrownBy(() -> LogContext.run(LogContext.EVENT, "e", () -> {
                    throw new IllegalStateException("lost");
                }))
                .hasMessage("lost");

        assertThat(MDC.get("eventId")).isNull();
    }

    @Test
    void whateverRunsForATenantSaysSo() {
        UUID tenant = new UUID(0, 1);

        TenantScope.run(tenant, () -> {
            // The same tenant again, as nested work does. It must not take the field away.
            TenantScope.run(tenant, () -> {});
            assertThat(MDC.get("tenantId")).isEqualTo(tenant.toString());
        });

        assertThat(MDC.get("tenantId")).isNull();
    }

    @Test
    void anotherThreadHasToSayAgainWhatItIsAbout() throws Exception {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            String elsewhere = LogContext.call(
                    LogContext.PAYMENT,
                    "p",
                    () -> executor.submit(() -> MDC.get("paymentId")).get());

            assertThat(elsewhere).isNull();
        }
    }
}
