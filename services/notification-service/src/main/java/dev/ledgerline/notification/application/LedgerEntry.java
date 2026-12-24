package dev.ledgerline.notification.application;

import dev.ledgerline.common.money.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * An entry the ledger posted, as far as this service cares.
 *
 * @param accountType the ledger's account type; may be one this service has never heard of
 * @param credit true for a credit, false for a debit
 */
public record LedgerEntry(
        UUID tenantId,
        UUID accountId,
        String accountType,
        boolean credit,
        Money amount,
        UUID transactionId,
        String reference,
        Instant occurredAt) {}
