package dev.ledgerline.reconciliation;

import dev.ledgerline.reconciliation.application.Unavailable;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Lets one chosen call to another service go wrong, before or after it did its work. */
final class Faults {

    enum Fault {
        /** Not done, and we are told to try again. */
        UNAVAILABLE,
        /** Done, but the answer got lost. */
        ANSWER_LOST,
        /** Our process dies before the call. */
        CRASH_BEFORE,
        /** Our process dies after the call, before it can save the result. */
        CRASH_AFTER
    }

    static final class Crash extends RuntimeException {

        private static final long serialVersionUID = 1L;

        Crash(String call) {
            super("simulated crash at " + call);
        }
    }

    private final AtomicInteger untilFault = new AtomicInteger(-1);
    private final AtomicReference<String> nextCalled = new AtomicReference<>();
    private volatile Fault fault;
    private volatile String failedCall;

    /** The {@code number}th call from now goes wrong, once. */
    void at(int number, Fault kind) {
        failedCall = null;
        fault = kind;
        untilFault.set(number);
    }

    /** The next call with this name goes wrong, once. */
    void atNext(String call, Fault kind) {
        failedCall = null;
        fault = kind;
        nextCalled.set(call);
    }

    /** Which call went wrong; null if none did. */
    String failedCall() {
        return failedCall;
    }

    void clear() {
        untilFault.set(-1);
        nextCalled.set(null);
        failedCall = null;
    }

    private boolean isNext(String call) {
        return call.equals(nextCalled.get()) && nextCalled.getAndSet(null) != null;
    }

    <T> T around(String call, Supplier<T> work) {
        boolean itsTurn = untilFault.getAndUpdate(left -> left >= 0 ? left - 1 : left) == 1;
        if (!itsTurn && !isNext(call)) {
            return work.get();
        }
        failedCall = call;
        if (fault == Fault.ANSWER_LOST || fault == Fault.CRASH_AFTER) {
            var _ = work.get();
        }
        throw switch (fault) {
            case UNAVAILABLE, ANSWER_LOST -> new Unavailable("simulated " + fault + " at " + call, null);
            case CRASH_BEFORE, CRASH_AFTER -> new Crash(call);
        };
    }
}
