package dev.ledgerline.notification.application;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.notification.domain.Notification;
import dev.ledgerline.notification.domain.Notification.Kind;
import java.util.Set;

/** Decides who hears about what. */
public final class NotificationService {

    /**
     * Accounts that belong to somebody. Money we owe them is a credit, so a credit is money in. The
     * rest, such as PSP clearing or fees, are Acme's own.
     */
    private static final Set<String> HOLDER_ACCOUNTS = Set.of("CUSTOMER_WALLET", "MERCHANT");
    /** Moves money between the parts of one account. To its holder nothing happened. */
    private static final String INTERNAL = "CONSOLIDATION";

    private final NotificationStore notifications;
    private final IdGenerator ids;

    public NotificationService(NotificationStore notifications, IdGenerator ids) {
        this.notifications = notifications;
        this.ids = ids;
    }

    /** Queues a notification for the account's holder, if the account has one. */
    public void entryPosted(LedgerEntry entry) {
        if (!HOLDER_ACCOUNTS.contains(entry.accountType())
                || entry.transactionType().equals(INTERNAL)) {
            return;
        }
        notifications.add(new Notification(
                ids.next(),
                entry.tenantId(),
                entry.accountId(),
                entry.credit() ? Kind.MONEY_IN : Kind.MONEY_OUT,
                entry.amount(),
                entry.transactionId(),
                entry.reference(),
                entry.occurredAt()));
    }
}
