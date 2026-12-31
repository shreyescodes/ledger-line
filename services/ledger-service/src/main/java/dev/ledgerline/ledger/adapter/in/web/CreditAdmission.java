package dev.ledgerline.ledger.adapter.in.web;

import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.domain.TenantId;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

/**
 * Parks competing credits before the JDBC transaction needs a pool connection. Postgres still owns
 * the locks that protect the books. Other replicas, debits and scheduled work can reach it directly.
 *
 * <p>Off by default: no measurement shows a gain so far. A payment with a fee also credits the
 * tenant's one account for fees, so all of a tenant's merchant payments wait for each other here
 * (ADR-0044).
 */
@Component
final class CreditAdmission {

    private final ConcurrentMap<Recipient, Queue> queues = new ConcurrentHashMap<>();
    private final long maxWaitNanos;
    private final boolean enabled;

    CreditAdmission(
            @Value("${ledger.posting.strategy:ORDERED_LOCKS}") PostingStrategyName strategy,
            @Value("${ledger.posting.credit-admission-enabled:false}") boolean enabled,
            @Value("${ledger.posting.credit-admission-timeout:PT4S}") String timeout) {
        this.enabled = enabled && strategy == PostingStrategyName.ORDERED_LOCKS;
        this.maxWaitNanos = Duration.parse(timeout).toNanos();
        if (maxWaitNanos <= 0) {
            throw new IllegalArgumentException("credit admission needs a positive timeout");
        }
    }

    <T> T await(TenantId tenant, List<UUID> credits, Supplier<T> posting) {
        if (!enabled || credits.isEmpty()) {
            return posting.get();
        }
        List<UUID> ordered = credits.stream().distinct().sorted().toList();
        long deadline = System.nanoTime() + maxWaitNanos;
        List<Admission> admitted = new ArrayList<>(ordered.size());
        try {
            for (UUID account : ordered) {
                Recipient recipient = new Recipient(tenant, account);
                ReentrantLock lock = retain(recipient);
                boolean acquired = false;
                try {
                    acquired = lock.tryLock(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
                    if (!acquired) {
                        throw busy();
                    }
                    admitted.add(new Admission(recipient, lock));
                } finally {
                    if (!acquired) {
                        release(recipient);
                    }
                }
            }
            return posting.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw busy();
        } finally {
            for (Admission admission : admitted.reversed()) {
                admission.lock().unlock();
                release(admission.recipient());
            }
        }
    }

    // Count owners and waiters together. The map never replaces a lock someone can still acquire.
    private ReentrantLock retain(Recipient recipient) {
        return queues.compute(
                        recipient,
                        (_, current) -> current == null
                                ? new Queue(new ReentrantLock(true), 1)
                                : new Queue(current.lock(), current.users() + 1))
                .lock();
    }

    private void release(Recipient recipient) {
        queues.computeIfPresent(
                recipient,
                (_, current) -> current.users() == 1 ? null : new Queue(current.lock(), current.users() - 1));
    }

    private record Recipient(TenantId tenant, UUID account) {}

    private record Queue(ReentrantLock lock, int users) {}

    private record Admission(Recipient recipient, ReentrantLock lock) {}

    private static ErrorResponseException busy() {
        HttpStatus status = HttpStatus.CONFLICT;
        return new ErrorResponseException(
                status,
                LedgerProblems.of(
                        status,
                        "posting-contention",
                        "Too much contention, retry later",
                        new IllegalStateException("The receiving account is busy")),
                null);
    }
}
