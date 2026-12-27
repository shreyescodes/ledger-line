package dev.ledgerline.ledger.application;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.ledger.domain.AccountBalance;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldId;
import dev.ledgerline.ledger.domain.HoldStatus;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.UnknownAccountException;
import dev.ledgerline.ledger.domain.UnknownHoldException;
import java.time.Clock;
import java.time.Instant;

/**
 * Authorize, capture, void and expire holds (DOMAIN.md §6, ADR-0016). Each changes the hold and
 * the account's held balance, and announces it, in one database transaction.
 *
 * <p>Lock order, everywhere: the hold's row first, then balance rows in account-id order.
 */
public final class HoldService {

    private final HoldStore holds;
    private final AccountStore accounts;
    private final PostingStrategy posting;
    private final LedgerEvents events;
    private final IdGenerator ids;
    private final Clock clock;

    public HoldService(
            HoldStore holds,
            AccountStore accounts,
            PostingStrategy posting,
            LedgerEvents events,
            IdGenerator ids,
            Clock clock) {
        this.holds = holds;
        this.accounts = accounts;
        this.posting = posting;
        this.events = events;
        this.ids = ids;
        this.clock = clock;
    }

    /**
     * Reserves {@code amount} of the account's available balance.
     *
     * @param expiresAt when the hold may be released automatically; null means never
     */
    public Hold authorize(TenantId tenant, AccountId account, Money amount, String reference, Instant expiresAt) {
        return posting.inTransaction(() -> {
            Hold hold = Hold.active(
                    new HoldId(ids.next()), tenant, account, amount, reference, Instant.now(clock), expiresAt);
            AccountBalance balance =
                    accounts.lockBalance(tenant, account).orElseThrow(() -> new UnknownAccountException(account));
            accounts.saveHeld(balance.reserve(amount), hold.createdAt());
            holds.insert(hold);
            events.holdChanged(hold);
            return hold;
        });
    }

    public Hold hold(TenantId tenant, HoldId id) {
        return holds.find(tenant, id).orElseThrow(() -> new UnknownHoldException(id));
    }

    /**
     * Turns a hold into a posted transaction that takes at most the held amount out of the held
     * account. Whatever the transaction doesn't take becomes available again.
     */
    public Capture capture(HoldId id, TransactionDraft draft) {
        return posting.inTransaction(() -> {
            Hold hold = locked(draft.tenantId(), id);
            PostedTransaction posted = posting.postCapture(hold, draft);
            Hold captured = hold.capture(posted.id(), posted.recordedAt());
            holds.saveResolution(captured);
            events.holdChanged(captured);
            return new Capture(captured, posted);
        });
    }

    /** Releases a hold without moving money. */
    public Hold voidHold(TenantId tenant, HoldId id) {
        return posting.inTransaction(() -> release(locked(tenant, id).voided(Instant.now(clock))));
    }

    /**
     * Releases holds whose time ran out, each in its own transaction. Safe to run on several
     * instances at once: the row lock decides who expires a hold, and the others find it resolved.
     *
     * <p>One hold that can't be released doesn't stop the rest: the others are done first, and then
     * the failure is thrown. Otherwise the oldest broken hold would block all expiry for good.
     *
     * @return how many holds this call expired
     */
    public int expireDue(int limit) {
        Instant now = Instant.now(clock);
        int expired = 0;
        RuntimeException failure = null;
        for (HoldStore.DueHold due : holds.due(now, limit)) {
            try {
                if (expire(due, now)) {
                    expired++;
                }
            } catch (RuntimeException e) {
                if (failure == null) {
                    failure = new IllegalStateException("some holds could not be expired, first: " + due.hold(), e);
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
        return expired;
    }

    private boolean expire(HoldStore.DueHold due, Instant now) {
        return TenantScope.call(
                due.tenant().value(),
                () -> posting.inTransaction(() -> {
                    Hold hold = locked(due.tenant(), due.hold());
                    if (hold.status() != HoldStatus.ACTIVE) {
                        return false; // captured, voided or expired since we looked
                    }
                    release(hold.expire(now));
                    return true;
                }));
    }

    private Hold locked(TenantId tenant, HoldId id) {
        return holds.lock(tenant, id).orElseThrow(() -> new UnknownHoldException(id));
    }

    private Hold release(Hold resolved) {
        AccountId account = resolved.accountId();
        AccountBalance balance = accounts.lockBalance(resolved.tenantId(), account)
                .orElseThrow(() -> new UnknownAccountException(account));
        accounts.saveHeld(balance.release(resolved.amount()), resolved.resolvedAt());
        holds.saveResolution(resolved);
        events.holdChanged(resolved);
        return resolved;
    }

    /** A captured hold and the transaction that captured it. */
    public record Capture(Hold hold, PostedTransaction transaction) {}
}
