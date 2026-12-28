package dev.ledgerline.observability;

import dev.ledgerline.common.log.LogContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import org.slf4j.MDC;

/** Spans get the same ids as log lines, so a trace can be found by its payment. */
final class LogContextSpanProcessor implements SpanProcessor {

    @Override
    public void onStart(Context parent, ReadWriteSpan span) {
        for (String field : LogContext.FIELDS) {
            String value = MDC.get(field);
            if (value != null) {
                span.setAttribute(field, value);
            }
        }
    }

    @Override
    public boolean isStartRequired() {
        return true;
    }

    @Override
    public void onEnd(ReadableSpan span) {}

    @Override
    public boolean isEndRequired() {
        return false;
    }
}
