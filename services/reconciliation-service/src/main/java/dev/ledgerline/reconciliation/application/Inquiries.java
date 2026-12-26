package dev.ledgerline.reconciliation.application;

import dev.ledgerline.reconciliation.application.ItemStore.Answer;
import dev.ledgerline.reconciliation.application.Payments.Standing;
import dev.ledgerline.reconciliation.domain.BookItem;
import dev.ledgerline.reconciliation.domain.MatchKey;
import dev.ledgerline.reconciliation.domain.Outlook;
import dev.ledgerline.reconciliation.domain.SettlementLine;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Asks the other services about items that only one side has. */
public final class Inquiries {

    private final Ledger ledger;
    private final Payments payments;

    public Inquiries(Ledger ledger, Payments payments) {
        this.ledger = ledger;
        this.payments = payments;
    }

    /**
     * Why don't the books have this line? Often because payment-service never heard the outcome. The
     * line is the outcome, so we tell it, and it posts the payment (DOMAIN.md E7.2).
     */
    public Answer about(TenantId tenant, SettlementLine line) {
        return line.type().isPayment() ? aboutPayment(tenant, line) : aboutChargeback(tenant, line);
    }

    private Answer aboutPayment(TenantId tenant, SettlementLine line) {
        UUID payment = line.paymentId();
        if (payment == null) {
            List<Standing> found = payments.withPspRef(tenant, line.pspRef());
            if (found.size() != 1) {
                return notComing(line, line.key(), "no payment of ours has the PSP's reference " + line.pspRef());
            }
            payment = found.getFirst().id();
        }
        MatchKey key = line.key(payment);
        Optional<Standing> standing = payments.settled(tenant, payment, line.pspRef(), line.amount());
        if (standing.isEmpty()) {
            return notComing(line, key, "payment-service doesn't know payment " + payment);
        }
        Payments.Status status = standing.get().status();
        if (standing.get().transactionId() != null) {
            List<BookItem> books = booked(tenant, payment.toString(), key);
            return books.isEmpty()
                    ? notComing(line, key, "payment " + payment + " is in the books, but not as " + line.type())
                    : new Answer(line, key, Outlook.COMING, "payment " + payment + " was just booked", books);
        }
        return switch (status) {
            case FAILED, UNKNOWN ->
                notComing(line, key, "payment " + payment + " is " + status + " in payment-service");
            case IN_PROGRESS, COMPLETED -> coming(line, key, "payment " + payment + " is still being booked");
        };
    }

    private Answer aboutChargeback(TenantId tenant, SettlementLine line) {
        List<BookItem> books = booked(tenant, line.pspRef(), line.key());
        if (!books.isEmpty()) {
            return new Answer(line, line.key(), Outlook.COMING, "it was just booked", books);
        }
        Optional<Standing> standing =
                line.paymentId() == null ? Optional.empty() : payments.find(tenant, line.paymentId());
        if (standing.isEmpty() || standing.get().transactionId() == null) {
            return notComing(line, line.key(), "it is about a payment that isn't in the books");
        }
        return coming(line, line.key(), "payment-service hasn't booked chargeback " + line.pspRef());
    }

    private List<BookItem> booked(TenantId tenant, String reference, MatchKey key) {
        return ledger.withReference(tenant, reference).stream()
                .flatMap(transaction -> BookItem.of(transaction).stream())
                .filter(item -> item.key().equals(key))
                .toList();
    }

    private static Answer coming(SettlementLine line, MatchKey key, String note) {
        return new Answer(line, key, Outlook.COMING, note, List.of());
    }

    private static Answer notComing(SettlementLine line, MatchKey key, String note) {
        return new Answer(line, key, Outlook.NOT_COMING, note, List.of());
    }

    /**
     * Whether the PSP should have settled a transaction that moved no money through it. A payment on
     * us goes through the PSP. A transfer that somebody posted to the ledger directly doesn't.
     */
    public boolean isPayment(TenantId tenant, BookItem onUs) {
        try {
            return payments.find(tenant, UUID.fromString(onUs.reference())).isPresent();
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
