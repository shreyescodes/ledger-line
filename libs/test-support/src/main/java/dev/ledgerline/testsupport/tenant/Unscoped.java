package dev.ledgerline.testsupport.tenant;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/**
 * Runs work outside the test's tenant scope, on another thread: the way a scheduled job runs, or
 * another tenant's request. Its exceptions reach the caller as they are.
 */
public final class Unscoped {

    private Unscoped() {}

    public static <T> T call(Callable<T> work) {
        FutureTask<T> task = new FutureTask<>(work);
        Thread.ofPlatform().name("unscoped").start(task);
        try {
            return task.get();
        } catch (ExecutionException e) {
            throw sneaky(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public static void run(Runnable work) {
        Unscoped.<Void>call(() -> {
            work.run();
            return null;
        });
    }

    @SuppressWarnings("unchecked")
    private static <X extends Throwable> RuntimeException sneaky(Throwable e) throws X {
        throw (X) e;
    }
}
