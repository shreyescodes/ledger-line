package dev.ledgerline.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.messaging.inbox.Inbox;
import dev.ledgerline.messaging.outbox.EventPublisher;
import dev.ledgerline.messaging.outbox.Outbox;
import dev.ledgerline.messaging.outbox.OutboxPublishException;
import dev.ledgerline.messaging.outbox.OutboxRelay;
import dev.ledgerline.tenancy.EveryTenant;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.events.TopicReader;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;

/** The outbox's promise: every committed event reaches Kafka, in order per key, crash or no crash. */
@MessagingIntegrationTest
class OutboxRelayIntegrationTest {

    private static final UUID TENANT = UUID.randomUUID();

    record Step(long number) {}

    @Autowired
    private Outbox outbox;

    @Autowired
    private Inbox inbox;

    @Autowired
    private EventCodec codec;

    @Autowired
    private JdbcTemplate service;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @Autowired
    private EveryTenant everyTenant;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private KafkaAdmin admin;

    @Autowired
    private KafkaContainer broker;

    private TransactionTemplate transactions;
    private String topic;

    @BeforeEach
    void setUp() {
        owner.execute("TRUNCATE outbox, inbox, effect, subject");
        transactions = new TransactionTemplate(transactionManager);
        topic = "test-" + UUID.randomUUID();
        admin.createOrModifyTopics(TopicBuilder.name(topic).partitions(3).build());
    }

    @Test
    void everyEventArrivesOnceAndInOrderWhenNothingGoesWrong() {
        List<EventEnvelope<Step>> events = append(1_200, 7);

        assertThat(relay(kafka::send).publishAll()).isEqualTo(1_200);

        List<ConsumerRecord<String, String>> records = published();
        assertThat(ids(records))
                .containsExactlyInAnyOrderElementsOf(
                        events.stream().map(EventEnvelope::id).toList());
        assertInOrderPerKey(records);
        assertThat(records)
                .allSatisfy(record -> assertThat(record.key())
                        .isEqualTo(codec.read(record.value()).key()));
        assertThat(waiting()).isZero();
        assertThat(relay(kafka::send).publishAll()).as("nothing is sent twice").isZero();
    }

    /** The relay is another thread, maybe hours later. Only the row knows where an event came from. */
    @Test
    void anEventCarriesTheTraceItWasWrittenIn() {
        append(1, 1);

        relay(kafka::send).publishAll();

        assertThat(published())
                .singleElement()
                .satisfies(record -> assertThat(record.headers().headers("traceparent"))
                        .singleElement()
                        .extracting(header -> new String(header.value(), StandardCharsets.US_ASCII))
                        .isEqualTo(MessagingIntegrationTest.TRACE));
    }

    @Test
    void anEventExistsOnlyIfItsChangeCommitted() {
        inTransaction(status -> {
            outbox.append(topic, List.of(event("a", 1)));
            status.setRollbackOnly();
        });
        assertThat(waiting()).isZero();

        assertThatThrownBy(() -> outbox.append(topic, List.of(event("a", 1))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(waiting()).isZero();
    }

    /**
     * The unavoidable gap: the broker has the events, and the relay dies before it can note that.
     * They must go out again, and the inbox must turn the repeats into nothing.
     */
    @Test
    void aCrashAfterTheBrokerConfirmedRepeatsEventsButNotTheirEffects() {
        List<EventEnvelope<Step>> events = append(100, 5);
        AtomicInteger sent = new AtomicInteger();
        EventPublisher diesAfterTheLastEvent = message -> {
            CompletableFuture<?> answer = kafka.send(message);
            if (sent.incrementAndGet() == 100) {
                answer.join();
                killTheRelaysConnection();
            }
            return answer;
        };

        assertThatThrownBy(() -> relay(diesAfterTheLastEvent).publishAll()).isInstanceOf(RuntimeException.class);
        assertThat(waiting()).as("the database knows nothing of it").isEqualTo(100);
        assertThat(relay(kafka::send).publishAll()).isEqualTo(100);

        List<ConsumerRecord<String, String>> records = published();
        assertThat(records).as("Kafka has everything twice").hasSize(200);
        records.forEach(record -> consume(codec.read(record.value())));
        assertThat(effects())
                .containsExactlyInAnyOrderElementsOf(
                        events.stream().map(EventEnvelope::id).toList());
    }

    /** Sequence numbers are taken before the commit, so they can become visible out of order. */
    @Test
    void anEventFromASlowTransactionIsNotSkipped() throws Exception {
        CountDownLatch appended = new CountDownLatch(1);
        CountDownLatch commit = new CountDownLatch(1);
        EventEnvelope<Step> slow = event("slow", 1);
        CompletableFuture<Void> slowly = CompletableFuture.runAsync(() -> inTransaction(status -> {
            outbox.append(topic, List.of(slow));
            appended.countDown();
            await(commit);
        }));
        await(appended);
        EventEnvelope<Step> fast = event("fast", 1);
        inTransaction(status -> outbox.append(topic, List.of(fast)));

        assertThat(relay(kafka::send).publishAll()).as("only the fast one").isEqualTo(1);
        commit.countDown();
        slowly.get(30, TimeUnit.SECONDS);
        assertThat(relay(kafka::send).publishAll()).as("the slow one").isEqualTo(1);

        assertThat(ids(published())).containsExactlyInAnyOrder(slow.id(), fast.id());
    }

    @Test
    void onlyOneRelayWorksAtATimeAndAnotherTakesOverWhenItDies() throws Exception {
        append(10, 2);
        CountDownLatch busy = new CountDownLatch(1);
        CompletableFuture<Object> stuck = new CompletableFuture<>();
        CompletableFuture<Integer> first = CompletableFuture.supplyAsync(() -> relay(message -> {
                    busy.countDown();
                    return stuck;
                })
                .publishAll());
        await(busy);

        assertThat(relay(kafka::send).publishAll())
                .as("a second relay stays out of the way")
                .isZero();

        killTheRelaysConnection();
        assertThat(relay(kafka::send).publishAll())
                .as("the lock went with the connection")
                .isEqualTo(10);
        stuck.complete(null);
        assertThatThrownBy(() -> first.get(30, TimeUnit.SECONDS))
                .as("the first one can't claim it published anything")
                .hasCauseInstanceOf(RuntimeException.class);
    }

    @Test
    void whenTheBrokerRefusesAnEventItAndTheOnesAfterItStay() {
        append(10, 1);
        AtomicInteger sent = new AtomicInteger();
        EventPublisher refusesTheFifth = message -> sent.incrementAndGet() == 5
                ? CompletableFuture.supplyAsync(() -> {
                    throw new IllegalStateException("broker says no");
                })
                : kafka.send(message);

        assertThatThrownBy(() -> relay(refusesTheFifth).publishAll())
                .isInstanceOf(OutboxPublishException.class)
                .hasMessageContaining("broker says no");
        assertThat(waiting()).isEqualTo(6);

        assertThat(relay(kafka::send).publishAll()).isEqualTo(6);
        assertThat(new HashSet<>(ids(published()))).hasSize(10);
        assertThat(waiting()).isZero();
    }

    /** Many writers on few keys, each locking its key's row first, as postings do. */
    @Test
    void aKeysEventsKeepTheOrderOfTheTransactionsThatMadeThem() throws Exception {
        for (String key : List.of("a", "b", "c")) {
            owner.update("INSERT INTO subject VALUES (?, 0)", key);
        }
        OutboxRelay relay = relay(kafka::send);
        List<CompletableFuture<Void>> writers = new ArrayList<>();
        for (int writer = 0; writer < 8; writer++) {
            String key = List.of("a", "b", "c").get(writer % 3);
            writers.add(CompletableFuture.runAsync(() -> {
                for (int i = 0; i < 50; i++) {
                    inTransaction(status -> {
                        Long version = service.queryForObject(
                                "UPDATE subject SET version = version + 1 WHERE id = ? RETURNING version",
                                Long.class,
                                key);
                        outbox.append(topic, List.of(event(key, version)));
                    });
                }
            }));
        }
        CompletableFuture<Void> all = CompletableFuture.allOf(writers.toArray(CompletableFuture[]::new));
        while (!all.isDone()) {
            relay.publishAll();
        }
        all.get(30, TimeUnit.SECONDS);
        relay.publishAll();

        List<ConsumerRecord<String, String>> records = published();
        assertThat(records).hasSize(400);
        assertInOrderPerKey(records);
    }

    @Test
    void cleanupDeletesOldPublishedEventsAndNeverAWaitingOne() {
        append(3, 1);
        relay(kafka::send).publishAll();
        append(2, 1);
        OutboxRelay relay = relay(kafka::send);

        assertThat(relay.deletePublished(Instant.now().minus(Duration.ofHours(1)), 100))
                .as("too fresh")
                .isZero();
        assertThat(relay.deletePublished(Instant.now().plus(Duration.ofHours(1)), 100))
                .isEqualTo(3);
        assertThat(waiting()).isEqualTo(2);
    }

    @Test
    void lagIsTheAgeOfTheOldestWaitingEvent() {
        Instant tenMinutesAgo = Instant.now().minus(Duration.ofMinutes(10));
        assertThat(relay(kafka::send).lag()).isZero();
        inTransaction(status -> outbox.append(
                topic,
                List.of(new EventEnvelope<>(
                        UUID.randomUUID(), "test.step", 1, TENANT, "a", tenMinutesAgo, new Step(1)))));

        assertThat(relay(kafka::send).lag()).isBetween(Duration.ofMinutes(10), Duration.ofMinutes(11));

        relay(kafka::send).publishAll();
        assertThat(relay(kafka::send).lag()).isZero();
    }

    private OutboxRelay relay(EventPublisher publisher) {
        return new OutboxRelay(
                everyTenant.jdbc(),
                everyTenant.transactionManager(),
                publisher,
                Clock.systemUTC(),
                100,
                Duration.ofSeconds(30),
                new SimpleMeterRegistry());
    }

    /** Appends events over {@code keys} keys, numbered 1, 2, 3... within each key. */
    private List<EventEnvelope<Step>> append(int count, int keys) {
        List<EventEnvelope<Step>> events = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            events.add(event("key-" + i % keys, i / keys + 1));
        }
        inTransaction(status -> outbox.append(topic, events));
        return events;
    }

    /** Like a request: in a tenant's scope, as the service's own role. */
    private void inTransaction(Consumer<TransactionStatus> work) {
        TenantScope.run(TENANT, () -> transactions.executeWithoutResult(work));
    }

    private static EventEnvelope<Step> event(String key, long number) {
        return new EventEnvelope<>(UUID.randomUUID(), "test.step", 1, TENANT, key, Instant.now(), new Step(number));
    }

    private void consume(EventEnvelope<?> event) {
        inbox.once("test", event, () -> service.update("INSERT INTO effect VALUES (?)", event.id()));
    }

    private List<UUID> effects() {
        return owner.queryForList("SELECT event_id FROM effect", UUID.class);
    }

    private long waiting() {
        return owner.queryForObject("SELECT count(*) FROM outbox WHERE published_at IS NULL", Long.class);
    }

    /** Ends the database session that holds the relay's lock, as a crash of its process would. */
    private void killTheRelaysConnection() {
        assertThat(owner.queryForList(
                        "SELECT pg_terminate_backend(pid) FROM pg_locks WHERE locktype = 'advisory' AND granted",
                        Boolean.class))
                .containsExactly(true);
    }

    private List<ConsumerRecord<String, String>> published() {
        return TopicReader.readAll(broker.getBootstrapServers(), topic);
    }

    private List<UUID> ids(List<ConsumerRecord<String, String>> records) {
        return records.stream().map(record -> codec.read(record.value()).id()).toList();
    }

    private void assertInOrderPerKey(List<ConsumerRecord<String, String>> records) {
        Map<String, Long> last = new HashMap<>();
        Set<String> outOfOrder = new HashSet<>();
        for (ConsumerRecord<String, String> record : records) {
            long number = codec.read(record.value()).data().get("number").asLong();
            if (number != last.getOrDefault(record.key(), 0L) + 1) {
                outOfOrder.add(record.key() + ": " + last.get(record.key()) + " then " + number);
            }
            last.put(record.key(), number);
        }
        assertThat(outOfOrder).isEmpty();
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
