package dev.ledgerline.messaging;

/**
 * A message this consumer can never process, however often it tries: not JSON, missing fields, or a
 * version it doesn't know. It goes straight to the dead-letter topic.
 */
public class MalformedEventException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public MalformedEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
