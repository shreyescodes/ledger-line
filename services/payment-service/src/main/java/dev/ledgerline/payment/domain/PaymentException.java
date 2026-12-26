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

    /** All refunds together would exceed the payment (invariant I16). */
    public static final class RefundTooLarge extends PaymentException {

        private static final long serialVersionUID = 1L;

        public RefundTooLarge(String message) {
            super(message);
        }
    }
}
