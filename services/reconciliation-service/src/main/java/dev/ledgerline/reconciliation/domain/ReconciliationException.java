package dev.ledgerline.reconciliation.domain;

import java.time.LocalDate;
import java.util.UUID;

/** Something that was asked for and can't be done. */
public abstract sealed class ReconciliationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private ReconciliationException(String message) {
        super(message);
    }

    public static final class UnknownBreak extends ReconciliationException {

        private static final long serialVersionUID = 1L;

        public UnknownBreak(UUID id) {
            super("there is no break " + id);
        }
    }

    public static final class UnknownDay extends ReconciliationException {

        private static final long serialVersionUID = 1L;

        public UnknownDay(LocalDate day) {
            super(day + " was never reconciled");
        }
    }

    /** The PSP makes a day's file once the day is over, in UTC. */
    public static final class DayNotOver extends ReconciliationException {

        private static final long serialVersionUID = 1L;

        public DayNotOver(LocalDate day) {
            super(day + " isn't over yet");
        }
    }

    /** Days build on each other: what one left open, the next one may find. */
    public static final class OutOfOrder extends ReconciliationException {

        private static final long serialVersionUID = 1L;

        public OutOfOrder(LocalDate day, LocalDate next) {
            super("the next day to reconcile is " + next + ", not " + day);
        }
    }

    /** The break is resolved already, in another way, or resolves itself. */
    public static final class NotOpen extends ReconciliationException {

        private static final long serialVersionUID = 1L;

        public NotOpen(String message) {
            super(message);
        }
    }

    /** The resolution doesn't fit the break. */
    public static final class InvalidResolution extends ReconciliationException {

        private static final long serialVersionUID = 1L;

        public InvalidResolution(String message) {
            super(message);
        }
    }

    /** The ledger said no to a resolution, e.g. because a wallet doesn't have that much. */
    public static final class ResolutionRefused extends ReconciliationException {

        private static final long serialVersionUID = 1L;

        public ResolutionRefused(String message) {
            super(message);
        }
    }
}
