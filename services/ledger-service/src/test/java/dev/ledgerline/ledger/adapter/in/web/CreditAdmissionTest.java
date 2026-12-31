package dev.ledgerline.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.TenantId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

class CreditAdmissionTest {

    @Test
    void aBusyRecipientQueuesWithoutBlockingAnUnrelatedCredit() throws Exception {
        var admission = new CreditAdmission(PostingStrategyName.ORDERED_LOCKS, true, "PT0.15S");
        var tenant = new TenantId(UUID.randomUUID());
        var free = new UUID(0, 1);
        var busy = new UUID(0, 2);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);

        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var original = threads.submit(() -> admission.await(tenant, List.of(busy), () -> {
                entered.countDown();
                try {
                    release.await();
                    return "committed";
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(error);
                }
            }));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> admission.await(tenant, List.of(free, busy), () -> {
                            throw new AssertionError("the queued request must not open a transaction");
                        }))
                        .isInstanceOf(ErrorResponseException.class);
                assertThat(admission.await(tenant, List.of(free), () -> "unrelated"))
                        .isEqualTo("unrelated");
            } finally {
                release.countDown();
            }
            assertThat(original.get(5, TimeUnit.SECONDS)).isEqualTo("committed");
            assertThat(admission.await(tenant, List.of(busy, busy), () -> "retry"))
                    .isEqualTo("retry");
        }
    }
}
