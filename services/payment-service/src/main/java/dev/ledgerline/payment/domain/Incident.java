package dev.ledgerline.payment.domain;

import java.util.UUID;

/**
 * Something that doesn't add up and that the service won't guess about. A person decides.
 *
 * @param tenant null if we can't tell
 * @param subject the payment or chargeback it is about, as the PSP or we name it
 */
public record Incident(TenantId tenant, UUID subject, Kind kind, String detail) {

    public enum Kind {
        /** The PSP says something that contradicts what it said before, or what we asked for. */
        CONTRADICTING_OUTCOME,
        /** The PSP tells us about a payment that we don't have. */
        UNKNOWN_PAYMENT,
        /** The ledger refuses to post a payment that the PSP executed, or to release its hold. */
        LEDGER_REFUSED,
        /** The books can't take the chargeback automatically. */
        CHARGEBACK_NOT_POSTED,
        /** The payer got the money back twice: by refund and by chargeback. */
        REFUNDED_AND_CHARGED_BACK
    }

    public static Incident about(Payment payment, Kind kind, String detail) {
        return new Incident(payment.tenant(), payment.id().value(), kind, detail);
    }
}
