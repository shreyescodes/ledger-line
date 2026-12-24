package dev.ledgerline.messaging;

/** Topic names. Like the schemas, they are part of the contract between services. */
public final class EventTopics {

    /** Everything ledger-service publishes, keyed by account id. */
    public static final String LEDGER = "ledger.events";

    /** The results of payments, published by payment-service and keyed by payment id. */
    public static final String PAYMENT = "payment.events";

    private EventTopics() {}
}
