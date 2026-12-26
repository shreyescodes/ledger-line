package dev.ledgerline.payment.application;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.Posting;
import dev.ledgerline.payment.domain.SystemAccount;
import dev.ledgerline.payment.domain.TenantId;
import java.util.UUID;

/**
 * The ledger. Every write has an idempotency key that is fixed for its payment and step, so asking
 * again after a lost answer finds the first result instead of doing the work twice.
 *
 * <p>All methods throw {@link Refused} if the ledger said no, and {@link Unavailable} if it didn't
 * say anything we can rely on.
 */
public interface Ledger {

    AccountInfo account(TenantId tenant, UUID account);

    /** The tenant's own account of this kind, opened if there is none. */
    UUID systemAccount(TenantId tenant, SystemAccount type, CurrencyCode currency);

    /** Reserves money without an expiry: we alone decide when it is safe to release it. Returns the hold's id. */
    UUID hold(TenantId tenant, IdempotencyKey key, UUID account, Money amount, String reference);

    /** Posts the transaction and releases the hold, together. Returns the transaction's id. */
    UUID capture(TenantId tenant, IdempotencyKey key, UUID hold, Posting posting);

    void voidHold(TenantId tenant, IdempotencyKey key, UUID hold);

    /** Returns the transaction's id. */
    UUID post(TenantId tenant, IdempotencyKey key, Posting posting);

    record AccountInfo(AccountKind kind, CurrencyCode currency) {}

    /** The ledger's answer is no, and it will stay no. */
    final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;

        /**
         * A refusal with its reason.
         *
         * @param code the ledger's problem type, such as {@code insufficient-funds}
         */
        public Refused(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** No answer, or one that means "try again". The work may or may not have been done. */
    final class Unavailable extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
