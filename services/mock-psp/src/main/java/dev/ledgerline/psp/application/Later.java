package dev.ledgerline.psp.application;

import java.time.Duration;

/** Runs something after a delay. */
@FunctionalInterface
public interface Later {

    void run(Duration delay, Runnable task);
}
