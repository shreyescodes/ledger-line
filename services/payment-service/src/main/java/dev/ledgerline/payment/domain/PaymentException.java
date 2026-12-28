package dev.ledgerline.payment.domain;

/** A request that is refused before there is a payment. */
public abstract sealed class PaymentException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private PaymentException(String message) {
        super(message);
    }

    /** The ends or the amount don't fit the type of payment. */
    public static final class InvalidPayment extends PaymentException {

        private static final long serialVersionUID = 1L;

        public InvalidPayment(String message) {
            super(message);
        }
    }

    public static final class UnknownPayment extends PaymentException {

        private static final long serialVersionUID = 1L;

        public UnknownPayment(PaymentId id) {
            super("there is no payment " + id);
        }
    }

    /** Only merchant payments that went through can be refunded. */
    public static final class NotRefundable extends PaymentException {

        private static final long serialVersionUID = 1L;

        public NotRefundable(String message) {
            super(message);
        }
    }

    /** The account doesn't exist, or it is of a kind that can't be used for this. */
    public static final class AccountNotAllowed extends PaymentException {

        private static final long serialVersionUID = 1L;

        public AccountNotAllowed(String message) {
            super(message);
        }
    }

    /** Doesn't say which address: that is personal data, and messages end up in logs. */
    public static final class UnknownAddress extends PaymentException {

        private static final long serialVersionUID = 1L;

        public UnknownAddress() {
            super("there is no such payment address");
        }
    }

    /** It leads to another account, or did once. */
    public static final class AddressTaken extends PaymentException {

        private static final long serialVersionUID = 1L;

        public AddressTaken() {
            super("this payment address belongs to another account");
        }
    }

    public static final class UnknownCollectRequest extends PaymentException {

        private static final long serialVersionUID = 1L;

        public UnknownCollectRequest(CollectId id) {
            super("there is no collect request " + id);
        }
    }

    /** It was approved or declined already, or it was too late. */
    public static final class CollectRequestClosed extends PaymentException {

        private static final long serialVersionUID = 1L;

        public CollectRequestClosed(String message) {
            super(message);
        }
    }

    /** All refunds together would exceed the payment (invariant I16). */
    public static final class RefundTooLarge extends PaymentException {

        private static final long serialVersionUID = 1L;

        public RefundTooLarge(String message) {
            super(message);
        }
    }
}
