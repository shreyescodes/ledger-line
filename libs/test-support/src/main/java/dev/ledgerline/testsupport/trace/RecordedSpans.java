package dev.ledgerline.testsupport.trace;

import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps every span that ends, for tests that ask what belongs to one trace. Add it as a bean. */
public final class RecordedSpans implements SpanProcessor {

    private final List<SpanData> spans = new CopyOnWriteArrayList<>();

    /**
     * What has happened so far in one trace, in the order it ended.
     *
     * @param traceparent the trace as it was saved or sent, in the W3C format
     */
    public List<SpanData> in(String traceparent) {
        String trace = traceId(traceparent);
        return spans.stream().filter(span -> span.getTraceId().equals(trace)).toList();
    }

    /** The names of {@link #in}. */
    public List<String> namesIn(String traceparent) {
        return in(traceparent).stream().map(SpanData::getName).toList();
    }

    /** The part of a {@code traceparent} that is the same in every service. */
    public static String traceId(String traceparent) {
        return traceparent.split("-", -1)[1];
    }

    @Override
    public void onStart(Context parent, ReadWriteSpan span) {}

    @Override
    public boolean isStartRequired() {
        return false;
    }

    @Override
    public void onEnd(ReadableSpan span) {
        spans.add(span.toSpanData());
    }

    @Override
    public boolean isEndRequired() {
        return true;
    }
}
