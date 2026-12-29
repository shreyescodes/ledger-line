package dev.ledgerline.messaging.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Moves events from the outbox table to Kafka (ADR-0017). An event is marked as published only
 * after the broker confirmed it. A crash in between publishes it again, which consumers recognise
 * by its id. So events can repeat, but none is ever lost.
 *
 * <p>Every instance of a service runs a relay, but an advisory lock lets only one work at a time:
 * two at once could overtake each other and mix up the order of a key's events. Postgres frees the
 * lock when the holder's connection dies, so another instance takes over after a crash.
 */
public final class OutboxRelay {

    /** Any fixed number will do, as long as nothing else in this database uses it ("outbox"). */
    private static final long LOCK = 0x6F7574626F78L;

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final EventPublisher publisher;
    private final Clock clock;
    private final int batchSize;
    private final Duration sendTimeout;
    private final Counter published;

    public OutboxRelay(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            EventPublisher publisher,
            Clock clock,
            int batchSize,
            Duration sendTimeout,
            MeterRegistry meters) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
        this.publisher = publisher;
        this.clock = clock;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.published = Counter.builder("outbox.published")
                .description("Events the broker confirmed. Counts an event again if it had to be sent again")
                .register(meters);
    }

    /** Publishes everything that is waiting, one batch per transaction. Returns how many events. */
    public int publishAll() {
        int total = 0;
        int batch;
        do {
            batch = publishBatch();
            total += batch;
        } while (batch == batchSize);
        return total;
    }

    /**
     * Publishes the oldest waiting events.
     *
     * @return how many; 0 if there are none or another instance is at it
     * @throws OutboxPublishException if the broker refused an event. Those before it are done; it
     *     and those after it stay in the outbox.
     */
    public int publishBatch() {
        Outcome outcome = transactions.execute(status -> {
            if (!lock()) {
                return Outcome.NOTHING;
            }
            List<Waiting> batch = oldest();
            Outcome sent = send(batch);
            markPublished(batch.subList(0, sent.published()));
            return sent;
        });
        published.increment(outcome.published());
        if (outcome.failure() != null) {
            throw outcome.failure();
        }
        return outcome.published();
    }

    /** How long the oldest waiting event has been waiting; zero if there is none. */
    public Duration lag() {
        return jdbc.sql("SELECT occurred_at FROM outbox WHERE published_at IS NULL ORDER BY seq LIMIT 1")
                .query((rs, n) -> rs.getTimestamp(1).toInstant())
                .optional()
                .map(oldest -> Duration.between(oldest, Instant.now(clock)))
                .filter(Duration::isPositive)
                .orElse(Duration.ZERO);
    }

    /** Deletes up to {@code limit} events published before {@code cutoff}. Returns how many. */
    public int deletePublished(Instant cutoff, int limit) {
        return jdbc.sql("""
                        DELETE FROM outbox WHERE seq IN (
                            SELECT seq FROM outbox WHERE published_at < :cutoff
                            ORDER BY published_at LIMIT :limit FOR UPDATE SKIP LOCKED)
                        """)
                .param("cutoff", Timestamp.from(cutoff))
                .param("limit", limit)
                .update();
    }

    private boolean lock() {
        return jdbc.sql("SELECT pg_try_advisory_xact_lock(:lock)")
                .param("lock", LOCK)
                .query(Boolean.class)
                .single();
    }

    /**
     * Looks for unpublished rows, not for rows after the last one published. Sequence numbers are
     * handed out before the commit, so a slow transaction can show up later with a lower number; a
     * relay that only looked ahead would skip it for good.
     */
    private List<Waiting> oldest() {
        return jdbc.sql("""
                        SELECT seq, event_id, topic, event_key, payload, traceparent FROM outbox
                        WHERE published_at IS NULL ORDER BY seq LIMIT :limit
                        """)
                .param("limit", batchSize)
                .query((rs, n) -> new Waiting(
                        rs.getLong("seq"),
                        rs.getString("event_id"),
                        rs.getString("topic"),
                        rs.getString("event_key"),
                        rs.getString("payload"),
                        rs.getString("traceparent")))
                .list();
    }

    /**
     * Sends the batch, then waits for the broker's answers. Everything before the first failure
     * counts as published. What comes after it is sent again even if the broker took it, because
     * skipping only the failed event would change the order for good.
     */
    private Outcome send(List<Waiting> batch) {
        List<CompletableFuture<?>> answers = new ArrayList<>();
        for (Waiting event : batch) {
            CompletableFuture<?> answer = start(event);
            answers.add(answer);
            if (answer.isCompletedExceptionally()) {
                break;
            }
        }
        long deadline = System.nanoTime() + sendTimeout.toNanos();
        for (int i = 0; i < answers.size(); i++) {
            Throwable problem = await(answers.get(i), deadline);
            if (problem != null) {
                Waiting event = batch.get(i);
                return new Outcome(
                        i,
                        new OutboxPublishException(
                                "couldn't publish event " + event.eventId() + " to " + event.topic() + ": " + problem,
                                problem));
            }
        }
        return new Outcome(answers.size(), null);
    }

    private CompletableFuture<?> start(Waiting event) {
        try {
            return publisher.send(event.message());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private static Throwable await(CompletableFuture<?> answer, long deadline) {
        try {
            answer.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            return null;
        } catch (ExecutionException e) {
            return e.getCause();
        } catch (TimeoutException e) {
            return e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e;
        }
    }

    private void markPublished(List<Waiting> events) {
        if (events.isEmpty()) {
            return;
        }
        jdbc.sql("UPDATE outbox SET published_at = :now WHERE seq IN (:seqs)")
                .param("now", Timestamp.from(Instant.now(clock)))
                .param("seqs", events.stream().map(Waiting::seq).toList())
                .update();
    }

    private record Waiting(long seq, String eventId, String topic, String key, String payload, String trace) {

        /** With the trace in the header where consumers look for it, so that they go on with it. */
        ProducerRecord<String, String> message() {
            ProducerRecord<String, String> message = new ProducerRecord<>(topic, key, payload);
            if (trace != null) {
                message.headers().add("traceparent", trace.getBytes(StandardCharsets.US_ASCII));
            }
            return message;
        }
    }

    private record Outcome(int published, OutboxPublishException failure) {
        static final Outcome NOTHING = new Outcome(0, null);
    }
}
