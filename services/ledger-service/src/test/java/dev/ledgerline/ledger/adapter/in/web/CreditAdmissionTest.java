package dev.ledgerline.ledger.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.TenantId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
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

    @Test
    void isOffUnlessAskedFor() {
        var context = new ApplicationContextRunner().withBean(CreditAdmission.class);

        context.run(ledger -> assertThat(waitsForABusyAccount(ledger.getBean(CreditAdmission.class)))
                .isFalse());
        context.withPropertyValues(
                        "ledger.posting.credit-admission-enabled=true",
                        "ledger.posting.credit-admission-timeout=PT0.15S")
                .run(ledger -> assertThat(waitsForABusyAccount(ledger.getBean(CreditAdmission.class)))
                        .isTrue());
    }

    /** What keeps the queue from being switched on for real payments: they share the account for fees. */
    @Test
    void theFeeAccountMakesPaymentsToDifferentMerchantsWaitForEachOther() {
        var admission = new CreditAdmission(PostingStrategyName.ORDERED_LOCKS, true, "PT0.15S");
        var tenant = new TenantId(UUID.randomUUID());
        var fees = UUID.randomUUID();

        admission.await(tenant, List.of(UUID.randomUUID(), fees), () -> {
            assertThatThrownBy(() -> onAnotherThread(
                            () -> admission.await(tenant, List.of(UUID.randomUUID(), fees), () -> "posted")))
                    .hasCauseInstanceOf(ErrorResponseException.class);
            return "posted";
        });
    }

    private static boolean waitsForABusyAccount(CreditAdmission admission) {
        var tenant = new TenantId(UUID.randomUUID());
        var account = UUID.randomUUID();
        return admission.await(tenant, List.of(account), () -> {
            try {
                onAnotherThread(() -> admission.await(tenant, List.of(account), () -> "posted"));
                return false;
            } catch (ExecutionException refused) {
                assertThat(refused).hasCauseInstanceOf(ErrorResponseException.class);
                return true;
            }
        });
    }

    private static <T> T onAnotherThread(Callable<T> work) throws ExecutionException {
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            return threads.submit(work).get(5, TimeUnit.SECONDS);
        } catch (InterruptedException | TimeoutException error) {
            throw new IllegalStateException(error);
        }
    }
}
