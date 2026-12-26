package dev.ledgerline.reconciliation.adapter.batch;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemStreamReader;

/**
 * Reads page after page, each one after the last item of the page before. Spring Batch saves that
 * item's cursor with every chunk, so a restarted step goes on behind the last chunk that was saved.
 *
 * <p>Not final, because Spring makes a proxy of it: there is one reader per running step.
 *
 * @param <T> what it reads
 * @param <K> what identifies an item, in reading order; its {@code toString} can be read back
 */
class CursorReader<T, K> implements ItemStreamReader<T> {

    private static final String CURSOR = "cursor";

    private final Function<K, List<T>> pageAfter;
    private final Function<T, K> cursorOf;
    private final Function<String, K> parse;
    private final Deque<T> page = new ArrayDeque<>();
    private K last;

    /**
     * Describes what to read.
     *
     * @param pageAfter the items after one; after null, the first ones
     */
    CursorReader(Function<K, List<T>> pageAfter, Function<T, K> cursorOf, Function<String, K> parse) {
        this.pageAfter = pageAfter;
        this.cursorOf = cursorOf;
        this.parse = parse;
    }

    @Override
    public void open(ExecutionContext context) {
        page.clear();
        last = context.containsKey(CURSOR) ? parse.apply(context.getString(CURSOR)) : null;
    }

    @Override
    public T read() {
        if (page.isEmpty()) {
            page.addAll(pageAfter.apply(last));
        }
        T next = page.poll();
        if (next != null) {
            last = cursorOf.apply(next);
        }
        return next;
    }

    @Override
    public void update(ExecutionContext context) {
        if (last != null) {
            context.putString(CURSOR, last.toString());
        }
    }
}
