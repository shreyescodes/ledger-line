package dev.ledgerline.e2e;

import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Counts the answers that each client of a crash test has had. A test that kills a service every
 * few seconds has to wait until all clients got through in between. With fixed pauses, one of them
 * can go without an answer for several restarts on a slow machine, and give up.
 */
final class Answers {

    private final AtomicIntegerArray byClient;

    Answers(int clients) {
        byClient = new AtomicIntegerArray(clients);
    }

    /** To be called by the client itself. */
    void add(int client) {
        byClient.incrementAndGet(client);
    }

    int[] soFar() {
        int[] counts = new int[byClient.length()];
        for (int i = 0; i < counts.length; i++) {
            counts[i] = byClient.get(i);
        }
        return counts;
    }

    /**
     * Waits until each client has had an answer that isn't in {@code before}. This ends in any case,
     * because a client without an answer gives up by itself and its error is thrown here.
     */
    void awaitOneMoreForEveryone(int[] before, List<? extends Future<?>> clients) throws Exception {
        for (int i = 0; i < before.length; i++) {
            while (byClient.get(i) == before[i]) {
                if (clients.get(i).isDone()) {
                    var _ = clients.get(i).get();
                    throw new IllegalStateException("client " + i + " has stopped");
                }
                Thread.sleep(20);
            }
        }
    }
}
