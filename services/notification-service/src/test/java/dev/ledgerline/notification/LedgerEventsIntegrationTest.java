package dev.ledgerline.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.notification.application.NotificationStore;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.events.EventSchemas;
import dev.ledgerline.testsupport.events.TopicReader;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * What happens to a ledger event here when all goes well, when it comes twice, when it is garbage,
 * when it keeps failing and when the database is gone (ADR-0019).
 */
@NotificationIntegrationTest
class LedgerEventsIntegrationTest {

    private static final String DEAD_LETTERS = "ledger.events-notification-dlt";
    private static final String FIRST_RETRY = "ledger.events-notification-retry-0";

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private KafkaContainer broker;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @Autowired
    private PostgreSQLContainer postgres;

    /** The real store, unless a test makes it fail. */
    @MockitoSpyBean
    private NotificationStore store;

    @Autowired
    private MeterRegistry meters;

    private final UUID account = UUID.randomUUID();

    @AfterEach
    void stopFailing() {
        reset(store);
    }

    @Test
    void anEntryOnAWalletBecomesANotification() {
        send(account, entry(account, "CUSTOMER_WALLET", "CREDIT", 100_000));
        send(account, entry(account, "CUSTOMER_WALLET", "DEBIT", 25_000));

        await().untilAsserted(() -> assertThat(notifications(account))
                .containsExactlyInAnyOrder("MONEY_IN 100000 INR", "MONEY_OUT 25000 INR"));
    }

    @Test
    void theSameEventFiveTimesIsOneNotification() {
        String event = entry(account, "MERCHANT", "CREDIT", 39_200);
        for (int i = 0; i < 5; i++) {
            send(account, event);
        }
        sendAndAwaitMarker();

        assertThat(notifications(account)).containsExactly("MONEY_IN 39200 INR");
    }

    @Test
    void acmesOwnAccountsGetNoNotification() {
        send(account, entry(account, "PSP_CLEARING", "DEBIT", 100_000));
        send(account, entry(account, "SOMETHING_NEW", "DEBIT", 100_000));
        sendAndAwaitMarker();

        assertThat(notifications(account)).isEmpty();
        assertThat(sentTo(DEAD_LETTERS)).isEmpty();
    }

    /** A merchant knows its account, and not the part of it that took the entry (ADR-0048). */
    @Test
    void anEntryOnAPartNotifiesTheWholeAccount() {
        UUID part = UUID.randomUUID();
        String onPart = entry(part, "MERCHANT", "CREDIT", 980)
                .replace("\"accountType\"", "\"partOf\":\"" + account + "\",\"accountType\"");
        send(part, onPart);
        send(
                part,
                onPart.replaceAll("\"transactionType\":\"[A-Z_]+\"", "\"transactionType\":\"CONSOLIDATION\"")
                        .replaceFirst("\"id\":\"[^\"]+\"", "\"id\":\"" + UUID.randomUUID() + "\""));
        sendAndAwaitMarker();

        assertThat(notifications(account))
                .as("collecting money from parts is nobody's business")
                .containsExactly("MONEY_IN 980 INR");
        assertThat(notifications(part)).isEmpty();
    }

    /** How long events take from the fact to their effect (Stage 8). */
    @Test
    void theDelayIsMeasured() {
        Timer delay = meters.get("events.delay")
                .tag("consumer", "notification-service")
                .timer();
        long before = delay.count();
        String event = entry(account, "CUSTOMER_WALLET", "CREDIT", 100);

        send(account, event);
        send(account, event);
        sendAndAwaitMarker();

        await().untilAsserted(() -> assertThat(delay.count())
                .as("the event and the marker, and the repetition doesn't count")
                .isEqualTo(before + 2));
    }

    /** The consumer's own number would stand still here, because it only counts when it fetches. */
    @Test
    void aConsumerThatIsStuckFallsBehind() {
        CountDownLatch stuck = new CountDownLatch(1);
        doAnswer(call -> {
                    stuck.await();
                    return call.callRealMethod();
                })
                .when(store)
                .add(argThat(notification -> notification != null
                        && notification.accountId().equals(account)
                        && notification.amount().amount() == 1));
        try {
            for (int i = 1; i <= 5; i++) {
                send(account, entry(account, "CUSTOMER_WALLET", "CREDIT", i));
            }
            await().untilAsserted(() -> assertThat(lag()).isEqualTo(5));
        } finally {
            stuck.countDown();
        }

        await().untilAsserted(() -> assertThat(notifications(account)).hasSize(5));
        await().untilAsserted(() -> assertThat(lag()).isZero());
    }

    /** The consumer's side of the contract: it can read every event the schemas document. */
    @Test
    void everyDocumentedEventCanBeRead() {
        for (EventSchemas.Released schema : EventSchemas.all()) {
            for (String example : schema.examples()) {
                send(account, example);
            }
        }
        sendAndAwaitMarker();

        assertThat(sentTo(FIRST_RETRY)).isEmpty();
        assertThat(sentTo(DEAD_LETTERS)).isEmpty();
    }

    @Test
    void garbageGoesStraightToTheDeadLettersAndTheNextEventGoesAhead() {
        String good = entry(account, "CUSTOMER_WALLET", "CREDIT", 100);
        send(account, "not json");
        send(account, good.replace("\"version\":1", "\"version\":2"));
        send(account, good.replace("\"amount\":100", "\"amount\":-100"));
        send(account, good.replace("\"side\":\"CREDIT\",", ""));
        send(account, good);

        await().untilAsserted(() -> assertThat(notifications(account)).hasSize(1));
        await().untilAsserted(() -> assertThat(sentTo(DEAD_LETTERS)).hasSize(4));
        assertThat(sentTo(FIRST_RETRY)).as("no point in trying again").isEmpty();
    }

    @Test
    void aStubbornEventIsRetriedWithoutHoldingUpTheOthers() {
        AtomicInteger attempts = new AtomicInteger();
        failFor(100, attempts, 2);
        send(account, entry(account, "CUSTOMER_WALLET", "CREDIT", 100));
        send(account, entry(account, "CUSTOMER_WALLET", "CREDIT", 200));

        await().untilAsserted(() -> assertThat(notifications(account)).hasSize(2));
        assertThat(notifications(account))
                .as("the second event didn't wait for the first")
                .containsExactly("MONEY_IN 200 INR", "MONEY_IN 100 INR");
        assertThat(attempts).hasValue(3);
        assertThat(sentTo(DEAD_LETTERS)).isEmpty();
    }

    @Test
    void anEventThatNeverWorksEndsInTheDeadLettersAndCanBeReplayedSafely() {
        AtomicInteger attempts = new AtomicInteger();
        failFor(100, attempts, Integer.MAX_VALUE);
        String event = entry(account, "CUSTOMER_WALLET", "CREDIT", 100);
        send(account, event);

        await().untilAsserted(
                        () -> assertThat(sentTo(DEAD_LETTERS)).singleElement().isEqualTo(event));
        assertThat(attempts).hasValue(4);
        assertThat(notifications(account)).isEmpty();

        reset(store); // the bug is fixed; somebody replays the dead letter, twice to be sure
        send(account, event);
        send(account, event);
        sendAndAwaitMarker();
        assertThat(notifications(account)).containsExactly("MONEY_IN 100 INR");
    }

    /**
     * Longer than all retries take together. If events went through the retry topics now, every one
     * that arrives during an outage would end up in the dead-letter topic.
     */
    @Test
    void anOutageOfTheDatabaseDelaysEventsButKillsNone() throws Exception {
        JdbcTemplate elsewhere = new JdbcTemplate(new DriverManagerDataSource(
                postgres.getJdbcUrl().replace("/" + postgres.getDatabaseName(), "/postgres"),
                postgres.getUsername(),
                postgres.getPassword()));
        String database = postgres.getDatabaseName();
        elsewhere.execute("ALTER DATABASE " + database + " ALLOW_CONNECTIONS false");
        elsewhere.queryForList("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = ?", database);
        try {
            for (int i = 1; i <= 20; i++) {
                send(account, entry(account, "CUSTOMER_WALLET", "CREDIT", i));
            }
            Thread.sleep(6_000);
        } finally {
            elsewhere.execute("ALTER DATABASE " + database + " ALLOW_CONNECTIONS true");
            // The connection pool pauses between attempts to connect; the other tests need it back too.
            await().atMost(Duration.ofSeconds(60))
                    .ignoreExceptions()
                    .until(() -> jdbc.queryForObject("SELECT true", Boolean.class));
        }

        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(notifications(account)).hasSize(20));
        assertThat(sentTo(FIRST_RETRY)).isEmpty();
        assertThat(sentTo(DEAD_LETTERS)).isEmpty();
    }

    private double lag() {
        return meters.get("events.lag").tag("topic", EventTopics.LEDGER).gauge().value();
    }

    private void failFor(long amount, AtomicInteger attempts, int times) {
        doAnswer(call -> {
                    if (attempts.incrementAndGet() <= times) {
                        throw new IllegalStateException("this one keeps failing");
                    }
                    return call.callRealMethod();
                })
                .when(store)
                .add(argThat(notification -> notification != null
                        && notification.accountId().equals(account)
                        && notification.amount().amount() == amount));
    }

    /** Same key, so same partition: once the marker is handled, everything before it was too. */
    private void sendAndAwaitMarker() {
        UUID marker = UUID.randomUUID();
        send(account, entry(marker, "CUSTOMER_WALLET", "CREDIT", 1));
        await().untilAsserted(() -> assertThat(notifications(marker)).hasSize(1));
    }

    private void send(UUID key, String message) {
        kafka.send(EventTopics.LEDGER, key.toString(), message).join();
    }

    /** What reached a topic because of this test. */
    private List<String> sentTo(String topic) {
        return TopicReader.readAll(broker.getBootstrapServers(), topic).stream()
                .filter(record -> account.toString().equals(record.key()))
                .map(ConsumerRecord::value)
                .toList();
    }

    /** In the order they were made. */
    private List<String> notifications(UUID holder) {
        return jdbc.queryForList(
                "SELECT kind || ' ' || amount || ' ' || currency FROM notification WHERE account_id = ? ORDER BY id",
                String.class,
                holder);
    }

    private static String entry(UUID account, String type, String side, long amount) {
        return """
                {"id":"%s","type":"ledger.entry.posted","version":1,"tenantId":"%s","key":"%s",\
                "occurredAt":"2026-11-02T09:30:00Z","data":{"entryId":"%s","transactionId":"%s",\
                "transactionType":"PAYMENT","accountId":"%s","accountType":"%s","accountSeq":1,\
                "side":"%s","amount":%d,"currency":"INR"}}""".formatted(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        account,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        account,
                        type,
                        side,
                        amount);
    }
}
