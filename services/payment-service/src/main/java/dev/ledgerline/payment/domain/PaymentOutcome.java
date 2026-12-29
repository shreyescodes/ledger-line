package dev.ledgerline.payment.domain;

import java.util.Set;

/**
 * How a payment ended, and if it didn't happen, whose no it was. A customer without money and a PSP
 * that is down both end in a failed payment, but only one of them is an outage.
 */
public enum PaymentOutcome {
    COMPLETED,
    /** We or the ledger said no before the PSP was asked, for example because the funds weren't there. */
    REFUSED,
    /** The PSP or a bank behind it said no. */
    DECLINED,
    /** Nobody said no. The PSP couldn't be reached, or didn't get round to it in time. */
    UNAVAILABLE;

    /** The payment was queued for the PSP for too long. */
    public static final String PSP_UNAVAILABLE = "PSP_UNAVAILABLE";

    /** The PSP has never heard of the payment, and it is too late for it to arrive. */
    public static final String NEVER_REACHED_THE_PSP = "NEVER_REACHED_THE_PSP";

    /** The PSP never told us, and its settlement files don't have the payment. */
    public static final String NEVER_SETTLED_BY_THE_PSP = "NEVER_SETTLED_BY_THE_PSP";

    /** The PSP's own word for a payment that it took on and couldn't execute before its deadline. */
    private static final String EXPIRED = "EXPIRED";

    private static final Set<String> NOBODY_SAID_NO =
            Set.of(PSP_UNAVAILABLE, NEVER_REACHED_THE_PSP, NEVER_SETTLED_BY_THE_PSP, EXPIRED);

    static PaymentOutcome of(Payment payment) {
        if (!payment.state().isFinal()) {
            throw new IllegalStateException("payment " + payment.id() + " is still " + payment.state());
        }
        if (payment.state() == PaymentState.COMPLETED) {
            return COMPLETED;
        }
        if (NOBODY_SAID_NO.contains(payment.failureCode())) {
            return UNAVAILABLE;
        }
        // The deadline is saved just before the payment is sent.
        return payment.validUntil() == null ? REFUSED : DECLINED;
    }
}
