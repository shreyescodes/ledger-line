package dev.ledgerline.payment.application;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.payment.application.CollectStore.Overdue;
import dev.ledgerline.payment.application.PaymentService.NewPayment;
import dev.ledgerline.payment.application.PaymentService.Reply;
import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.CollectId;
import dev.ledgerline.payment.domain.CollectRequest;
import dev.ledgerline.payment.domain.CollectStatus.Expired;
import dev.ledgerline.payment.domain.CollectStatus.Requested;
import dev.ledgerline.payment.domain.PaymentAddress;
import dev.ledgerline.payment.domain.PaymentException;
import dev.ledgerline.payment.domain.PaymentException.AccountNotAllowed;
import dev.ledgerline.payment.domain.PaymentException.UnknownCollectRequest;
import dev.ledgerline.payment.domain.PaymentType;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.payment.domain.Vpa;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Collect requests: a merchant asks, the customer approves or declines, or time runs out (ADR-0034).
 * Whoever decides holds the row's lock and looks at the status again, so there is one outcome.
 */
public final class CollectService {

    private static final Logger LOG = LoggerFactory.getLogger(CollectService.class);

    private final Transactions transactions;
    private final CollectStore collects;
    private final RequestStore requests;
    private final AddressService addresses;
    private final AccountCheck accounts;
    private final PaymentService payments;
    private final CollectEvents events;
    private final PaymentChanges changes;
    private final AuditTrail audit;
    private final IdGenerator ids;

    public CollectService(
            Transactions transactions,
            CollectStore collects,
            RequestStore requests,
            AddressService addresses,
            AccountCheck accounts,
            PaymentService payments,
            CollectEvents events,
            PaymentChanges changes,
            AuditTrail audit,
            IdGenerator ids) {
        this.transactions = transactions;
        this.collects = collects;
        this.requests = requests;
        this.addresses = addresses;
        this.accounts = accounts;
        this.payments = payments;
        this.events = events;
        this.changes = changes;
        this.audit = audit;
        this.ids = ids;
    }

    /**
     * What a merchant asks for.
     *
     * @param payee the merchant's account
     * @param payer the customer's address
     * @param validity how long the customer has to decide
     */
    public record NewCollect(UUID payee, Vpa payer, Money amount, String reference, Duration validity) {}

    /** Turns results into HTTP responses. Belongs to the web layer; the text is stored here. */
    public interface Responses {

        StoredResponse of(CollectRequest request);

        StoredResponse of(PaymentException refusal);
    }

    /** Asks a customer for money. A retry with the same key finds the first request instead of asking twice. */
    public Reply ask(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            NewCollect wanted,
            Responses responses) {
        Optional<Reply> earlier = transactions.inTransaction(() -> replay(tenant, key, fingerprint));
        if (earlier.isPresent()) {
            return earlier.get();
        }
        // No transaction is open here, because the ledger may take seconds to answer.
        Supplier<PaymentAddress> payer = checked(tenant, wanted);
        return transactions.inTransaction(() -> replay(tenant, key, fingerprint).orElseGet(() -> {
            StoredResponse response;
            try {
                response = responses.of(create(tenant, wanted, payer.get()));
            } catch (PaymentException refusal) {
                response = responses.of(refusal);
            }
            requests.insert(tenant, key, fingerprint, null, response, changes.now());
            return new Reply(response, false);
        }));
    }

    /**
     * Says yes for the customer and starts the payment, both in one transaction. The answer is about
     * the payment. If it fails later the request stays approved: one yes is good for one attempt.
     */
    public Reply approve(
            TenantId tenant,
            IdempotencyKey key,
            RequestFingerprint fingerprint,
            CollectId id,
            PaymentService.Responses responses) {
        return payments.pay(
                tenant,
                key,
                fingerprint,
                responses,
                now -> {
                    CollectRequest request = locked(tenant, id);
                    request.requireOpen(now);
                    return new NewPayment(
                            PaymentType.PAYMENT,
                            request.payer(),
                            request.payee(),
                            null,
                            request.amount(),
                            request.reference());
                },
                payment -> decided(locked(tenant, id)
                        .approved(payment.id(), payment.terms().createdAt())));
    }

    public CollectRequest decline(TenantId tenant, CollectId id) {
        return transactions.inTransaction(() -> {
            CollectRequest before = locked(tenant, id);
            CollectRequest after = before.declined(changes.now());
            if (!after.equals(before)) {
                decided(after);
            }
            return after;
        });
    }

    public CollectRequest view(TenantId tenant, CollectId id) {
        return collects.find(tenant, id)
                .orElseThrow(() -> new UnknownCollectRequest(id))
                .at(changes.now());
    }

    public List<CollectRequest> open(TenantId tenant, UUID payer, CollectId after, int limit) {
        return collects.open(tenant, payer, changes.now(), after, limit);
    }

    /**
     * Saves that requests have expired, so that others hear about it. Until then they can't be
     * approved either: the clock decides, not this job.
     *
     * @return how many it looked at
     */
    public int expireOverdue(int limit) {
        List<Overdue> overdue = collects.overdue(changes.now(), limit);
        for (Overdue request : overdue) {
            try {
                TenantScope.run(request.tenant().value(), () -> expire(request));
            } catch (RuntimeException e) {
                LOG.error("Couldn't close collect request {}; it is tried again", request.id(), e);
            }
        }
        return overdue.size();
    }

    private void expire(Overdue overdue) {
        transactions.inTransaction(() -> {
            CollectRequest before = locked(overdue.tenant(), overdue.id());
            CollectRequest after = before.at(changes.now());
            // Another instance may have been faster.
            if (!after.equals(before) && after.status() instanceof Expired) {
                collects.saveStatus(after);
                events.changed(after);
            }
            return null;
        });
    }

    private void decided(CollectRequest request) {
        collects.saveStatus(request);
        events.changed(request);
        audit.changed(target(request));
    }

    private CollectRequest create(TenantId tenant, NewCollect wanted, PaymentAddress payer) {
        Instant now = changes.now();
        CollectRequest request = new CollectRequest(
                new CollectId(ids.next()),
                tenant,
                payer.id(),
                payer.account(),
                wanted.payee(),
                wanted.amount(),
                wanted.reference(),
                now,
                now.plus(wanted.validity()),
                new Requested());
        collects.insert(request);
        events.changed(request);
        audit.changed(target(request));
        return request;
    }

    /** Whom to ask; or the refusal, which counts only if no other request with the same key was faster. */
    private Supplier<PaymentAddress> checked(TenantId tenant, NewCollect wanted) {
        try {
            PaymentAddress payer = addresses.resolve(tenant, wanted.payer());
            requireCurrency(accounts.require(tenant, wanted.payee(), Set.of(AccountKind.MERCHANT)), wanted);
            requireCurrency(accounts.require(tenant, payer.account(), Set.of(AccountKind.CUSTOMER_WALLET)), wanted);
            return () -> payer;
        } catch (PaymentException refusal) {
            return () -> {
                throw refusal;
            };
        }
    }

    private static void requireCurrency(Ledger.AccountInfo account, NewCollect wanted) {
        if (!account.currency().equals(wanted.amount().currency())) {
            throw new AccountNotAllowed(
                    "both accounts must be in " + wanted.amount().currency());
        }
    }

    private Optional<Reply> replay(TenantId tenant, IdempotencyKey key, RequestFingerprint fingerprint) {
        return requests.begin(tenant, key).map(earlier -> {
            if (!earlier.fingerprint().equals(fingerprint)) {
                throw new KeyReusedException(key);
            }
            return new Reply(earlier.response(), true);
        });
    }

    private CollectRequest locked(TenantId tenant, CollectId id) {
        return collects.lock(tenant, id).orElseThrow(() -> new UnknownCollectRequest(id));
    }

    private static String target(CollectRequest request) {
        return "collect request " + request.id();
    }
}
