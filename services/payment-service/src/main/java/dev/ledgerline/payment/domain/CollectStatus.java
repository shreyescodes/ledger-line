package dev.ledgerline.payment.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * What became of a collect request. Each state has exactly the data that belongs to it, so there is no
 * such thing as an approved request without a payment, or a declined one with one.
 */
public sealed interface CollectStatus {

    /** The payer hasn't decided yet. */
    record Requested() implements CollectStatus {}

    /**
     * The payer said yes.
     *
     * @param payment what that started. It has its own states, and can still fail.
     */
    record Approved(PaymentId payment, Instant at) implements CollectStatus {
        public Approved {
            Objects.requireNonNull(payment, "payment");
            Objects.requireNonNull(at, "at");
        }
    }

    /** The payer said no. */
    record Declined(Instant at) implements CollectStatus {
        public Declined {
            Objects.requireNonNull(at, "at");
        }
    }

    /** The payer said nothing in time. */
    record Expired(Instant at) implements CollectStatus {
        public Expired {
            Objects.requireNonNull(at, "at");
        }
    }

    /** Its name in the API, in events and in the database. */
    default String label() {
        return switch (this) {
            case Requested _ -> "REQUESTED";
            case Approved _ -> "APPROVED";
            case Declined _ -> "DECLINED";
            case Expired _ -> "EXPIRED";
        };
    }
}
