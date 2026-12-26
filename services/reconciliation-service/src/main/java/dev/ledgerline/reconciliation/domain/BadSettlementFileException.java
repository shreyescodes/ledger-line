package dev.ledgerline.reconciliation.domain;

/** The PSP's file can't be used. Nothing of it is imported; the PSP has to deliver it again. */
public final class BadSettlementFileException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public BadSettlementFileException(String message) {
        super(message);
    }

    static BadSettlementFileException at(int number, String problem) {
        return new BadSettlementFileException("line " + number + " of the settlement file: " + problem);
    }
}
