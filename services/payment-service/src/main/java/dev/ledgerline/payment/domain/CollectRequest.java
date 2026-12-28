package dev.ledgerline.payment.domain;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.CollectStatus.Approved;
import dev.ledgerline.payment.domain.CollectStatus.Declined;
import dev.ledgerline.payment.domain.CollectStatus.Expired;
import dev.ledgerline.payment.domain.CollectStatus.Requested;
import dev.ledgerline.payment.domain.PaymentException.CollectRequestClosed;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * A merchant asks a customer for money (ADR-0034). It is decided once, before it expires, and never
 * changes after that.
 *
 * @param payerAddress the id of the address that was asked
 * @param payer the customer's wallet
 * @param payee the merchant's account
 * @param reference the merchant's own opaque reference; may be null
 * @param expiresAt from this moment on it is too late to decide
 */
public record CollectRequest(
        CollectId id,
        TenantId tenant,
        UUID payerAddress,
        UUID payer,
        UUID payee,
        Money amount,
        String reference,
        Instant createdAt,
        Instant expiresAt,
        CollectStatus status) {

    public CollectRequest {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(payerAddress, "payerAddress");
        Objects.requireNonNull(payer, "payer");
        Objects.requireNonNull(payee, "payee");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(status, "status");
        if (!expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("a collect request must be open for some time");
        }
    }

    /** What counts at this time. A request has expired once its time is up, whether that was saved or not. */
    public CollectRequest at(Instant now) {
        boolean tooLate = status instanceof Requested && !now.isBefore(expiresAt);
        return tooLate ? with(new Expired(expiresAt)) : this;
    }

    public CollectRequest approved(PaymentId payment, Instant now) {
        requireOpen(now);
        return with(new Approved(payment, now));
    }

    /** Declining it again changes nothing. */
    public CollectRequest declined(Instant now) {
        if (status instanceof Declined) {
            return this;
        }
        requireOpen(now);
        return with(new Declined(now));
    }

    /**
     * Refuses if there is nothing left to decide.
     *
     * @throws CollectRequestClosed if it was decided, or its time is up
     */
    public void requireOpen(Instant now) {
        CollectStatus current = at(now).status();
        if (!(current instanceof Requested)) {
            throw new CollectRequestClosed("collect request " + id + " is " + current.label());
        }
    }

    /** When it got its status. */
    public Instant statusSince() {
        return switch (status) {
            case Requested _ -> createdAt;
            case Approved(var _, var at) -> at;
            case Declined(var at) -> at;
            case Expired(var at) -> at;
        };
    }

    /** The payment that the approval started; null if there is none. */
    public PaymentId payment() {
        return status instanceof Approved(var payment, var _) ? payment : null;
    }

    private CollectRequest with(CollectStatus next) {
        return new CollectRequest(
                id, tenant, payerAddress, payer, payee, amount, reference, createdAt, expiresAt, next);
    }
}
