package dev.ledgerline.psp.domain;

import java.time.Duration;

/**
 * How the PSP behaves until it is told otherwise.
 *
 * @param outcome what becomes of new payments
 * @param processingTime how long a payment stays PROCESSING, for the outcomes that start there
 * @param latency delay before the PSP starts working on a request. Longer than the client's time
 *     limit means: executed, but only after the client gave up.
 * @param fault what goes wrong with payment requests
 * @param faultPercent how many of the requests the fault hits, for a partial outage
 * @param faultTimes how many requests it hits at most; null for no limit
 * @param statusFault what goes wrong with status requests
 * @param webhooks what happens to webhooks
 * @param webhookDelay delay before a webhook is sent
 */
public record Behaviour(
        Outcome outcome,
        Duration processingTime,
        Duration latency,
        Fault fault,
        int faultPercent,
        Integer faultTimes,
        Fault statusFault,
        Webhooks webhooks,
        Duration webhookDelay) {

    public static final Behaviour NORMAL = new Behaviour(
            Outcome.SUCCEED,
            Duration.ZERO,
            Duration.ZERO,
            Fault.NONE,
            100,
            null,
            Fault.NONE,
            Webhooks.DELIVERED,
            Duration.ZERO);

    public enum Outcome {
        SUCCEED,
        DECLINE,
        /** Answers PROCESSING first. */
        PROCESS_THEN_SUCCEED,
        /** Answers PROCESSING first. */
        PROCESS_THEN_DECLINE;

        public boolean startsProcessing() {
            return this == PROCESS_THEN_SUCCEED || this == PROCESS_THEN_DECLINE;
        }

        public PaymentStatus result() {
            return this == SUCCEED || this == PROCESS_THEN_SUCCEED ? PaymentStatus.SUCCEEDED : PaymentStatus.DECLINED;
        }
    }

    /** Before and after look the same to the client. That is the whole difficulty. */
    public enum Fault {
        NONE,
        /** Never answers, and never executes the payment. */
        TIMEOUT_BEFORE,
        /** Executes the payment, and never answers. */
        TIMEOUT_AFTER,
        /** 503 without executing the payment. */
        ERROR_BEFORE,
        /** Executes the payment, then 500. */
        ERROR_AFTER,
        /** Executes the payment, then the connection breaks in the middle of the response. */
        DROP_AFTER;

        public boolean executes() {
            return this == NONE || this == TIMEOUT_AFTER || this == ERROR_AFTER || this == DROP_AFTER;
        }
    }

    public enum Webhooks {
        DELIVERED,
        LOST,
        /** The same event twice. */
        DUPLICATED,
        /** The result first, and then an older event saying the payment is still PROCESSING. */
        OUT_OF_ORDER,
        /** The result, and then a genuine event claiming the opposite. */
        CONTRADICTORY
    }
}
