package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.testsupport.containers.ContainerImages;
import dev.ledgerline.testsupport.containers.KafkaContainerConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import dev.ledgerline.testsupport.events.TopicReader;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;

/**
 * Stage 4 acceptance: killing the relay mid-flight loses nothing and duplicates nothing.
 *
 * <p>Clients send transfers to a real ledger-service while the test kills it with SIGKILL, again
 * and again, each time just as a batch of events starts to arrive in Kafka. The consumer,
 * notification-service, is killed too. In the end every transfer must have been posted once, and
 * every entry must have led to exactly one notification.
 */
@RequiresDocker
class RelayCrashTest {

    private static final String PASSWORD = "e2e-only";
    private static final int WALLETS = 10;
    private static final int CLIENTS = 16;
    private static final int LEDGER_KILLS = 5;
    private static final int CONSUMER_KILLS = 2;

    private final EventCodec codec = new EventCodec();
    private final PostgreSQLContainer postgres = new PostgreSQLContainer(ContainerImages.POSTGRES)
            .withDatabaseName("postgres")
            .withUsername("postgres")
            .withEnv("SERVICE_DB_PASSWORD", PASSWORD)
            .withCopyFileToContainer(
                    MountableFile.forHostPath(System.getProperty("e2e.databases"), 0755),
                    "/docker-entrypoint-initdb.d/01-service-databases.sh");
    private final KafkaContainer kafka = KafkaContainerConfiguration.create();

    private ServiceProcess ledger;
    private ServiceProcess notifications;
    private JdbcTemplate ledgerDb;
    private JdbcTemplate notificationDb;

    @BeforeEach
    void startEverything() throws Exception {
        postgres.start();
        kafka.start();
        ledgerDb = database("ledger");
        notificationDb = database("notification");
        ledger = new ServiceProcess(
                "ledger-service",
                Map.of(
                        "spring.datasource.url",
                        url("ledger"),
                        "spring.datasource.password",
                        PASSWORD,
                        "spring.flyway.password",
                        PASSWORD,
                        "spring.kafka.bootstrap-servers",
                        kafka.getBootstrapServers()));
        notifications = new ServiceProcess(
                "notification-service",
                Map.of(
                        "spring.datasource.url", url("notification"),
                        "spring.datasource.password", PASSWORD,
                        "spring.kafka.bootstrap-servers", kafka.getBootstrapServers()));
        // The consumer first, on purpose: it has to cope with a topic that doesn't exist yet.
        notifications.start();
        ledger.start();
    }

    @AfterEach
    void stopEverything() {
        if (ledger != null) {
            ledger.close();
        }
        if (notifications != null) {
            notifications.close();
        }
        kafka.stop();
        postgres.stop();
    }

    @Test
    void killingTheRelayMidFlightLosesAndDuplicatesNothing() throws Exception {
        try (HttpClient http = HttpClient.newHttpClient();
                ExecutorService pool = Executors.newFixedThreadPool(CLIENTS)) {
            LedgerClient client = new LedgerClient(ledger, http, UUID.randomUUID());
            String clearing = client.openAccount("PSP_CLEARING");
            List<String> wallets = new ArrayList<>();
            for (int i = 0; i < WALLETS; i++) {
                wallets.add(client.openAccount("CUSTOMER_WALLET"));
                client.fund(clearing, wallets.get(i), 1_000_000);
            }
            Load load = new Load();
            List<Future<List<String>>> clients = new ArrayList<>();
            for (int i = 0; i < CLIENTS; i++) {
                int offset = i;
                clients.add(pool.submit(() -> load.run(client, wallets, offset)));
            }

            List<Long> waitingAtKill = new ArrayList<>();
            try (TopicReader watcher = new TopicReader(kafka.getBootstrapServers(), EventTopics.LEDGER)) {
                for (int kill = 1; kill <= LEDGER_KILLS; kill++) {
                    Thread.sleep(500); // let some load through between kills
                    watcher.toTheEnd();
                    while (watcher.next().isEmpty()) {
                        // wait for the first message of the next batch...
                    }
                    ledger.kill(); // ...and strike before the relay can finish it
                    waitingAtKill.add(waiting());
                    ledger.launch();
                    if (kill <= CONSUMER_KILLS) {
                        notifications.kill();
                        notifications.launch();
                    }
                    ledger.awaitReady();
                }
            }
            notifications.awaitReady();
            load.stop = true;
            List<String> transfers = new ArrayList<>();
            for (Future<List<String>> running : clients) {
                transfers.addAll(running.get(2, TimeUnit.MINUTES));
            }
            await().atMost(Duration.ofMinutes(1)).until(() -> waiting() == 0);
            // Everything has to be consumed, repeats too, before a late duplicate can be ruled out.
            // Kafka first waits for the killed consumers' sessions to time out.
            await().atMost(Duration.ofMinutes(2)).until(this::consumerLag, lag -> lag == 0);

            check(transfers, client.retries.get(), waitingAtKill);
        }
    }

    private void check(List<String> transfers, int retries, List<Long> waitingAtKill) {
        // What the ledger says happened, from the consumer's point of view.
        List<String> expected = ledgerDb.queryForList("""
                SELECT e.transaction_id || ' ' || e.account_id || ' '
                       || CASE e.side WHEN 'CREDIT' THEN 'MONEY_IN' ELSE 'MONEY_OUT' END || ' ' || e.amount
                FROM entry e JOIN account a ON a.id = e.account_id WHERE a.type = 'CUSTOMER_WALLET'
                """, String.class);
        List<EventEnvelope<JsonNode>> messages =
                TopicReader.readAll(kafka.getBootstrapServers(), EventTopics.LEDGER).stream()
                        .map(message -> codec.read(message.value()))
                        .toList();
        Set<UUID> published = new HashSet<>();
        messages.forEach(event -> published.add(event.id()));
        List<String> notified = notified();

        System.out.printf(
                "CRASH ledger killed %d times (events waiting at each kill: %s), consumer killed %d times%n",
                LEDGER_KILLS, waitingAtKill, CONSUMER_KILLS);
        System.out.printf(
                "CRASH %d transfers over HTTP, %d client retries, %d events in the outbox%n",
                transfers.size(), retries, count(ledgerDb, "SELECT count(*) FROM outbox"));
        System.out.printf(
                "CRASH %d messages in Kafka: %d distinct events, %d repeats%n",
                messages.size(), published.size(), messages.size() - published.size());
        System.out.printf(
                "CRASH %d wallet entries, %d notifications, %d distinct%n",
                expected.size(), notified.size(), new HashSet<>(notified).size());

        assertThat(ledgerDb.queryForList(
                        "SELECT id::text FROM ledger_transaction WHERE type = 'TRANSFER'", String.class))
                .as("every transfer was posted, and only once")
                .containsExactlyInAnyOrderElementsOf(transfers);
        assertThat(published)
                .as("every event reached Kafka")
                .containsExactlyInAnyOrderElementsOf(ledgerDb.queryForList("SELECT event_id FROM outbox", UUID.class));
        assertThat(notified)
                .as("every entry led to exactly one notification")
                .containsExactlyInAnyOrderElementsOf(expected);
        assertInOrder(messages);
        for (String topic : List.of("ledger.events-notification-retry-0", "ledger.events-notification-dlt")) {
            assertThat(TopicReader.readAll(kafka.getBootstrapServers(), topic))
                    .as(topic)
                    .isEmpty();
        }
        assertThat(messages.size())
                .as("a kill hit between sending and marking, or else this run proved nothing")
                .isGreaterThan(published.size());
    }

    /** Leaving repeats aside, each account's entries come in the order of its history. */
    private static void assertInOrder(List<EventEnvelope<JsonNode>> messages) {
        Set<UUID> seen = new HashSet<>();
        Map<String, Long> last = new HashMap<>();
        for (EventEnvelope<JsonNode> event : messages) {
            if (event.type().equals("ledger.entry.posted") && seen.add(event.id())) {
                long seq = event.data().get("accountSeq").asLong();
                assertThat(seq).as("next entry of %s", event.key()).isEqualTo(last.getOrDefault(event.key(), 0L) + 1);
                last.put(event.key(), seq);
            }
        }
    }

    private List<String> notified() {
        return notificationDb.queryForList(
                "SELECT transaction_id || ' ' || account_id || ' ' || kind || ' ' || amount FROM notification",
                String.class);
    }

    private long waiting() {
        return count(ledgerDb, "SELECT count(*) FROM outbox WHERE published_at IS NULL");
    }

    /** Messages the consumer hasn't finished yet: the end of each partition minus its committed offset. */
    private long consumerLag() throws Exception {
        try (Admin admin = Admin.create(Map.of("bootstrap.servers", kafka.getBootstrapServers()))) {
            Map<TopicPartition, OffsetAndMetadata> done = admin.listConsumerGroupOffsets("notification-service")
                    .partitionsToOffsetAndMetadata()
                    .get();
            Map<TopicPartition, OffsetSpec> partitions = new HashMap<>();
            admin.describeTopics(List.of(EventTopics.LEDGER))
                    .allTopicNames()
                    .get()
                    .get(EventTopics.LEDGER)
                    .partitions()
                    .forEach(partition -> partitions.put(
                            new TopicPartition(EventTopics.LEDGER, partition.partition()), OffsetSpec.latest()));
            long lag = 0;
            for (var end : admin.listOffsets(partitions).all().get().entrySet()) {
                OffsetAndMetadata committed = done.get(end.getKey());
                lag += end.getValue().offset() - (committed == null ? 0 : committed.offset());
            }
            return lag;
        }
    }

    private static long count(JdbcTemplate database, String sql) {
        return database.queryForObject(sql, Long.class);
    }

    private JdbcTemplate database(String name) {
        return new JdbcTemplate(new DriverManagerDataSource(url(name), postgres.getUsername(), postgres.getPassword()));
    }

    private String url(String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(postgres.getHost(), postgres.getMappedPort(5432), database);
    }

    /** Transfers between random-looking pairs of wallets until told to stop. */
    private static final class Load {

        volatile boolean stop;

        List<String> run(LedgerClient client, List<String> wallets, int offset) throws InterruptedException {
            List<String> transfers = new ArrayList<>();
            for (int i = offset; !stop; i++) {
                String from = wallets.get(i % wallets.size());
                String to = wallets.get((i + 1 + offset % (wallets.size() - 1)) % wallets.size());
                transfers.add(client.transfer(from, to, 1 + i % 50));
            }
            return transfers;
        }
    }
}
