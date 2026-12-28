package dev.ledgerline.common.trace;

import java.util.function.Supplier;

/**
 * Keeps a trace in one piece where nothing else would: when work is saved to the database, and later
 * goes on in another thread, another instance, or after a crash.
 *
 * <p>Whoever saves the work saves {@link #current} with it, and whoever takes it up again calls {@link
 * #run} with that. Requests between services need none of this, there the HTTP clients do it.
 */
public interface Traces {

    /** Leaves no trace. */
    Traces NONE = new Traces() {
        @Override
        public String current() {
            return null;
        }

        @Override
        public <T> T call(String trace, String step, Supplier<T> work) {
            return work.get();
        }
    };

    /**
     * What this thread is part of right now, as text in the W3C format {@code traceparent}. Null if
     * it isn't part of a trace.
     */
    String current();

    /**
     * Does work as one step of a trace.
     *
     * @param trace what {@link #current} said when the work was saved. Null for work that belongs to
     *     what this thread is doing anyway; if that is nothing, a new trace begins
     * @param step what is done. One of a few names: it becomes a metric too
     */
    <T> T call(String trace, String step, Supplier<T> work);

    /** Does work as one step of a trace, see {@link #call}. */
    default void run(String trace, String step, Runnable work) {
        this.<Object>call(trace, step, () -> {
            work.run();
            return null;
        });
    }
}
