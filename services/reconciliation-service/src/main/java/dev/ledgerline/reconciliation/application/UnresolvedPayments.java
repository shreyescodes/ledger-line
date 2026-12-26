package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.application.DayStore.Day;
import dev.ledgerline.reconciliation.application.Payments.Unresolved;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/**
 * Tells payment-service about payments that are in no file. Only the absence from every file that
 * could have had a payment proves that the PSP never executed it (ADR-0027, invariant I15).
 */
public final class UnresolvedPayments {

    private static final int PAGE = 200;

    private final Payments payments;
    private final DayStore days;
    private final ItemStore items;
    private final int timingWindowDays;

    public UnresolvedPayments(Payments payments, DayStore days, ItemStore items, int timingWindowDays) {
        this.payments = payments;
        this.days = days;
        this.items = items;
        this.timingWindowDays = timingWindowDays;
    }

    public List<Unresolved> page(TenantId tenant, UUID after, int limit) {
        return payments.unresolved(tenant, after, limit);
    }

    /** Says what the files up to and including {@code day} have to say about a payment. */
    public void tell(TenantId tenant, LocalDate day, Unresolved payment) {
        if (items.hasLineFor(tenant, payment.id())) {
            // We told it the outcome already, and it didn't accept that. A person has to look.
            return;
        }
        var _ = isInNoFile(tenant, day, payment)
                ? payments.never(tenant, payment.id())
                : payments.notYet(tenant, payment.id());
    }

    private boolean isInNoFile(TenantId tenant, LocalDate day, Unresolved payment) {
        if (payment.validUntil() == null) {
            return false;
        }
        LocalDate lastPossible = utcDay(payment.validUntil()).plusDays(timingWindowDays);
        LocalDate firstPossible = utcDay(payment.createdAt());
        LocalDate firstRead = days.first(tenant).map(Day::date).orElse(day);
        return !day.isBefore(lastPossible) && !firstRead.isAfter(firstPossible);
    }

    public int count(TenantId tenant) {
        int count = 0;
        UUID after = null;
        List<Unresolved> page;
        do {
            page = payments.unresolved(tenant, after, PAGE);
            count += page.size();
            after = page.isEmpty() ? after : page.getLast().id();
        } while (!page.isEmpty());
        return count;
    }

    private static LocalDate utcDay(Instant instant) {
        return LocalDate.ofInstant(instant, ZoneOffset.UTC);
    }
}
