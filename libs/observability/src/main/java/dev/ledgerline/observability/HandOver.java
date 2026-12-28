package dev.ledgerline.observability;

import io.micrometer.context.ContextExecutorService;
import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ContextSnapshotFactory;
import io.micrometer.context.integration.Slf4jThreadLocalAccessor;
import java.util.concurrent.ExecutorService;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.support.ContextPropagatingTaskDecorator;

/**
 * Makes threads go on with the trace and the log context of whoever gives them work. Not with the
 * tenant: a thread has to open the scope of the tenant it works for by itself, so that it can't end up
 * in somebody else's.
 */
public final class HandOver {

    private static final ContextSnapshotFactory SNAPSHOTS = ContextSnapshotFactory.builder()
            .contextRegistry(new ContextRegistry()
                    .loadThreadLocalAccessors()
                    .registerThreadLocalAccessor(new Slf4jThreadLocalAccessor()))
            .build();

    private HandOver() {}

    /** The same threads, but each task sees what its submitter saw. */
    public static ExecutorService to(ExecutorService threads) {
        return ContextExecutorService.wrap(threads, SNAPSHOTS::captureAll);
    }

    /** For Spring's own executors. */
    public static TaskDecorator decorator() {
        return new ContextPropagatingTaskDecorator(SNAPSHOTS);
    }
}
