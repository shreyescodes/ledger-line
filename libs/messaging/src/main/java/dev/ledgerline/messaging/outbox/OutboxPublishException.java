package dev.ledgerline.messaging.outbox;

/** The broker didn't take an event. It stays in the outbox, so the next run tries it again. */
public class OutboxPublishException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public OutboxPublishException(String message, Throwable cause) {
        super(message, cause);
    }
}
