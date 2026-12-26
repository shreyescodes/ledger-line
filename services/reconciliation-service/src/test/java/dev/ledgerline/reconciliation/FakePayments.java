package dev.ledgerline.reconciliation;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.application.Payments;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** Knows payments like payment-service does, and finishes unknown ones when it hears that they settled. */
final class FakePayments implements Payments {

    /**
     * A payment.
     *
     * @param book posts it to the ledger
     */
    record Known(
            TenantId tenant,
            UUID id,
            String pspRef,
            Money amount,
            Status status,
            UUID transactionId,
            Instant createdAt,
            Instant validUntil,
            Supplier<UUID> book) {

        Known with(Status newStatus, UUID newTransactionId) {
            return new Known(tenant, id, pspRef, amount, newStatus, newTransactionId, createdAt, validUntil, book);
        }

        Standing toStanding() {
            return new Standing(id, status, transactionId);
        }
    }

    /** What payment-service was told, e.g. "NEVER". */
    record Told(UUID payment, String finding) {}

    private final Faults faults;
    private final Map<UUID, Known> payments = new HashMap<>();
    private final List<Told> told = new ArrayList<>();

    FakePayments(Faults faults) {
        this.faults = faults;
    }

    synchronized void add(Known payment) {
        payments.put(payment.id(), payment);
    }

    synchronized Status status(UUID payment) {
        return payments.get(payment).status();
    }

    /** What it was told about a payment, in order. */
    synchronized List<String> told(UUID payment) {
        return told.stream()
                .filter(one -> one.payment().equals(payment))
                .map(Told::finding)
                .toList();
    }

    @Override
    public synchronized Optional<Standing> find(TenantId tenant, UUID payment) {
        return faults.around("payments.find", () -> known(tenant, payment).map(Known::toStanding));
    }

    @Override
    public synchronized List<Standing> withPspRef(TenantId tenant, String pspRef) {
        return faults.around(
                "payments.withPspRef",
                () -> payments.values().stream()
                        .filter(one ->
                                one.tenant().equals(tenant) && one.pspRef().equals(pspRef))
                        .map(Known::toStanding)
                        .toList());
    }

    @Override
    public synchronized Optional<Standing> settled(TenantId tenant, UUID payment, String pspRef, Money amount) {
        return faults.around("payments.settled", () -> {
            told.add(new Told(payment, "SETTLED"));
            return known(tenant, payment).map(one -> {
                if (one.status() == Status.UNKNOWN && one.amount().equals(amount)) {
                    add(one.with(Status.COMPLETED, one.book().get()));
                }
                return payments.get(payment).toStanding();
            });
        });
    }

    @Override
    public synchronized Optional<Standing> notYet(TenantId tenant, UUID payment) {
        return faults.around("payments.notYet", () -> {
            told.add(new Told(payment, "NOT_YET"));
            return known(tenant, payment).map(Known::toStanding);
        });
    }

    @Override
    public synchronized Optional<Standing> never(TenantId tenant, UUID payment) {
        return faults.around("payments.never", () -> {
            told.add(new Told(payment, "NEVER"));
            return known(tenant, payment).map(one -> {
                if (one.status() == Status.UNKNOWN) {
                    add(one.with(Status.FAILED, null));
                }
                return payments.get(payment).toStanding();
            });
        });
    }

    @Override
    public synchronized List<Unresolved> unresolved(TenantId tenant, UUID after, int limit) {
        return faults.around(
                "payments.unresolved",
                () -> payments.values().stream()
                        .filter(one -> one.tenant().equals(tenant) && one.status() == Status.UNKNOWN)
                        .filter(one -> after == null || one.id().toString().compareTo(after.toString()) > 0)
                        .sorted(Comparator.comparing(one -> one.id().toString()))
                        .limit(limit)
                        .map(one -> new Unresolved(one.id(), one.createdAt(), one.validUntil()))
                        .toList());
    }

    private Optional<Known> known(TenantId tenant, UUID payment) {
        return Optional.ofNullable(payments.get(payment))
                .filter(one -> one.tenant().equals(tenant));
    }
}
