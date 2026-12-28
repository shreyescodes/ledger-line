package dev.ledgerline.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.log.LogContext;
import dev.ledgerline.common.trace.Traces;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** A trace stays in one piece over a database, other threads and a crash. */
class TracesTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";
    private static final String SAVED = "00-" + TRACE_ID + "-" + SPAN_ID + "-01";
    private static final String NOT_KEPT = "00-" + TRACE_ID + "-" + SPAN_ID + "-00";

    private static ConfigurableApplicationContext service;
    private static Traces traces;
    private static InMemorySpanExporter exported;

    @BeforeAll
    static void start() {
        service = new SpringApplicationBuilder(Service.class)
                .web(WebApplicationType.NONE)
                .run("--spring.application.name=some-service", "--spring.config.import=classpath:observability.yaml");
        traces = service.getBean(Traces.class);
        exported = service.getBean(InMemorySpanExporter.class);
    }

    @AfterAll
    static void stop() {
        service.close();
    }

    @BeforeEach
    void forget() {
        var _ = all(); // or the last test's spans arrive during this one
        exported.reset();
    }

    @Test
    void savedWorkGoesOnInItsTrace() {
        String within = traces.call(SAVED, "some.step", traces::current);

        SpanData step = only();
        assertThat(step.getTraceId()).isEqualTo(TRACE_ID);
        assertThat(step.getParentSpanId()).isEqualTo(SPAN_ID);
        assertThat(within).isEqualTo("00-" + TRACE_ID + "-" + step.getSpanId() + "-01");
        assertThat(traces.current()).as("nothing is left on the thread").isNull();
    }

    @Test
    void workWithoutATraceStartsOne() {
        traces.run(null, "some.step", () -> {});

        assertThat(only().getParentSpanContext().isValid()).isFalse();
    }

    @Test
    void workWithoutASavedTraceBelongsToWhatTheThreadIsDoing() {
        traces.run(SAVED, "outer", () -> traces.run(null, "inner", () -> {}));

        assertThat(all()).extracting(SpanData::getTraceId).containsExactly(TRACE_ID, TRACE_ID);
        assertThat(exported.getFinishedSpanItems().getFirst().getParentSpanId())
                .isEqualTo(exported.getFinishedSpanItems().getLast().getSpanId());
    }

    /** Whether a trace is kept is decided where it begins. Otherwise only pieces of it would be. */
    @Test
    void aTraceThatIsNotKeptStaysThatWay() {
        String within = traces.call(NOT_KEPT, "some.step", traces::current);

        assertThat(within).startsWith("00-" + TRACE_ID).endsWith("-00");
        assertThat(all()).isEmpty();
    }

    @Test
    void aFailureIsVisibleAndGoesOn() {
        assertThatThrownBy(() -> traces.run(SAVED, "some.step", () -> {
                    throw new IllegalStateException("on purpose");
                }))
                .hasMessage("on purpose");

        assertThat(only().getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void aStepCarriesTheIdsOfTheLogLines() {
        LogContext.run(LogContext.PAYMENT, "payment-1", () -> traces.run(SAVED, "some.step", () -> {}));

        assertThat(only().getAttributes().get(AttributeKey.stringKey("paymentId")))
                .isEqualTo("payment-1");
        assertThat(only().getAttributes().get(AttributeKey.stringKey("webhookId")))
                .isNull();
    }

    @Test
    void anotherThreadGoesOnWithTheTraceAndTheIds() throws Exception {
        try (ExecutorService plain = Executors.newSingleThreadExecutor();
                ExecutorService threads = HandOver.to(plain)) {
            String seen = LogContext.call(
                    LogContext.PAYMENT,
                    "payment-1",
                    () -> traces.call(SAVED, "some.step", () -> join(threads, TracesTest::context)));

            assertThat(seen).isEqualTo("payment-1 " + TRACE_ID + " " + TRACE_ID);
            assertThat(join(threads, TracesTest::context))
                    .as("the thread forgets it again")
                    .isEqualTo("null null null");
        }
    }

    private static String context() {
        String trace = traces.current();
        return MDC.get("paymentId") + " " + MDC.get("traceId") + " " + (trace == null ? null : trace.split("-", -1)[1]);
    }

    private static <T> T join(ExecutorService threads, Callable<T> work) {
        try {
            return threads.submit(work).get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SpanData only() {
        assertThat(all()).hasSize(1);
        return exported.getFinishedSpanItems().getFirst();
    }

    private static List<SpanData> all() {
        var _ = service.getBean(SdkTracerProvider.class).forceFlush().join(5, TimeUnit.SECONDS);
        return exported.getFinishedSpanItems();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class Service {

        @Bean
        InMemorySpanExporter exporter() {
            return InMemorySpanExporter.create();
        }
    }
}
