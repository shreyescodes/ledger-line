package dev.ledgerline.ledger.adapter.out.messaging;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.ledger.application.LedgerEvents;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.PostedEntry;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.outbox.Outbox;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Writes ledger events to the outbox. The key is always the account id, so a consumer sees each
 * account's history in order. The data records below are the published format: changing them means
 * changing the schemas in libs/messaging ({@code event-schemas/}, ADR-0018).
 */
@Component
class OutboxLedgerEvents implements LedgerEvents {

    private static final String ACCOUNT_OPENED = "ledger.account.opened";
    private static final String ENTRY_POSTED = "ledger.entry.posted";
    private static final String HOLD_CHANGED = "ledger.hold.changed";
    private static final int VERSION = 1;

    private final Outbox outbox;
    private final IdGenerator ids;

    OutboxLedgerEvents(Outbox outbox, IdGenerator ids) {
        this.outbox = outbox;
        this.ids = ids;
    }

    @Override
    public void accountOpened(Account account) {
        opened(account, null);
    }

    @Override
    public void partOpened(Account part, AccountId whole) {
        opened(part, whole);
    }

    private void opened(Account account, AccountId partOf) {
        AccountOpened data = new AccountOpened(
                account.id().value(),
                account.type().name(),
                account.currency().code(),
                account.holderRef(),
                value(partOf));
        publish(List.of(event(ACCOUNT_OPENED, account.tenantId(), account.id(), account.createdAt(), data)));
    }

    @Override
    public void transactionPosted(PostedTransaction transaction, Map<AccountId, EntryAccount> accounts) {
        List<EventEnvelope<?>> events = new ArrayList<>();
        for (PostedEntry entry : transaction.entries()) {
            EntryAccount account = accounts.get(entry.account());
            EntryPosted data = new EntryPosted(
                    entry.id().value(),
                    transaction.id().value(),
                    transaction.type().name(),
                    transaction.reference(),
                    entry.account().value(),
                    account.type().name(),
                    value(account.partOf()),
                    entry.accountSeq(),
                    entry.side().name(),
                    entry.amount().amount(),
                    entry.amount().currency().code());
            events.add(event(ENTRY_POSTED, transaction.tenantId(), entry.account(), transaction.recordedAt(), data));
        }
        publish(events);
    }

    @Override
    public void holdChanged(Hold hold) {
        HoldChanged data = new HoldChanged(
                hold.id().value(),
                hold.accountId().value(),
                hold.status().name(),
                hold.amount().amount(),
                hold.amount().currency().code(),
                hold.reference(),
                hold.expiresAt(),
                hold.capturedBy() == null ? null : hold.capturedBy().value());
        Instant at = hold.resolvedAt() == null ? hold.createdAt() : hold.resolvedAt();
        publish(List.of(event(HOLD_CHANGED, hold.tenantId(), hold.accountId(), at, data)));
    }

    private static UUID value(AccountId account) {
        return account == null ? null : account.value();
    }

    private <T> EventEnvelope<T> event(String type, TenantId tenant, AccountId account, Instant at, T data) {
        return new EventEnvelope<>(ids.next(), type, VERSION, tenant.value(), account.toString(), at, data);
    }

    private void publish(List<? extends EventEnvelope<?>> events) {
        outbox.append(EventTopics.LEDGER, events);
    }

    record AccountOpened(UUID accountId, String accountType, String currency, String holderRef, UUID partOf) {}

    record EntryPosted(
            UUID entryId,
            UUID transactionId,
            String transactionType,
            String reference,
            UUID accountId,
            String accountType,
            UUID partOf,
            long accountSeq,
            String side,
            long amount,
            String currency) {}

    record HoldChanged(
            UUID holdId,
            UUID accountId,
            String status,
            long amount,
            String currency,
            String reference,
            Instant expiresAt,
            UUID transactionId) {}
}
