package dev.ledgerline.reconciliation.application;

/** Another service gave no usable answer. Whatever was asked may or may not have been done. */
public final class Unavailable extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public Unavailable(String message, Throwable cause) {
        super(message, cause);
    }
}
