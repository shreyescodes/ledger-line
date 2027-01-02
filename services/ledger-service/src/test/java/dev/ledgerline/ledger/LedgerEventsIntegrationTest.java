package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.IdempotentRequests;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.PostingContentionException;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.application.StoredResponse;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountId;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.EntryDraft;
import dev.ledgerline.ledger.domain.Hold;
import dev.ledgerline.ledger.domain.HoldStatus;
import dev.ledgerline.ledger.domain.InsufficientFundsException;
import dev.ledgerline.ledger.domain.PostedTransaction;
import dev.ledgerline.ledger.domain.TransactionDraft;
import dev.ledgerline.ledger.domain.TransactionType;
import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.outbox.OutboxRelay;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.containers.KafkaContainerConfiguration;
import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import dev.ledgerline.testsupport.events.EventSchemas;
import dev.ledgerline.testsupport.events.TopicReader;
import dev.ledgerline.testsupport.tenant.TenantPerTest;
import dev.ledgerline.testsupport.tenant.Unscoped;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;

/** What the ledger tells the world, read back from a real Kafka topic (invariant I8, ADR-0017). */
@RequiresDocker
@ExtendWith(TenantPerTest.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({PostgresWithAppRoleConfiguration.class, KafkaContainerConfiguration.class})
class LedgerEventsIntegrationTest {

    @Autowired
    private LedgerService ledger;

    @Autowired
    private HoldService holds;

    @Autowired
    private List<PostingStrategy> strategies;

    @Autowired
    private IdempotentRequests requests;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @Autowired
    private KafkaContainer kafka;

    private final EventCodec codec = new EventCodec();
    private Books books;
    private Account alice;
    private Account bob;

    @BeforeEach
    void setUp() {
        books = new Books(ledger);
        alice = books.open(AccountType.CUSTOMER_WALLET, "INR");
        bob = books.open(AccountType.CUSTOMER_WALLET, "INR");
    }

    @Test
    void anAccountsHistoryArrivesInOrderAndMatchesTheSchemas() {
        books.fund(alice, 10_000);
        Hold captured = holds.authorize(books.tenant, alice.id(), rupees(4_000), "pay_1", null);
        PostedTransaction capture = holds.capture(
                        captured.id(),
                        new TransactionDraft(
                                books.tenant,
                                TransactionType.PAYMENT,
                                "pay_1",
                                List.of(
                                        EntryDraft.debit(alice.id(), rupees(3_000)),
                                        EntryDraft.credit(bob.id(), rupees(3_000)))))
                .transaction();
        Hold voided = holds.authorize(books.tenant, alice.id(), rupees(500), null, null);
        holds.voidHold(books.tenant, voided.id());
        Hold expiring = holds.authorize(
                books.tenant, alice.id(), rupees(600), null, Instant.now().plusMillis(50));
        await().pollInSameThread().until(() -> {
            Unscoped.run(() -> holds.expireDue(100));
            return holds.hold(books.tenant, expiring.id()).status() == HoldStatus.EXPIRED;
        });

        List<String> messages = messages();

        assertThat(messages).allSatisfy(EventSchemas::assertPublishable);
        assertThat(of(alice, messages).stream().map(LedgerEventsIntegrationTest::summary))
                .containsExactly(
                        "ledger.account.opened CUSTOMER_WALLET",
                        "ledger.entry.posted 1 CREDIT 10000 TOP_UP",
                        "ledger.hold.changed ACTIVE 4000",
                        "ledger.entry.posted 2 DEBIT 3000 PAYMENT",
                        "ledger.hold.changed CAPTURED 4000",
                        "ledger.hold.changed ACTIVE 500",
                        "ledger.hold.changed VOIDED 500",
                        "ledger.hold.changed ACTIVE 600",
                        "ledger.hold.changed EXPIRED 600");
        assertThat(of(bob, messages).stream().map(LedgerEventsIntegrationTest::summary))
                .containsExactly("ledger.account.opened CUSTOMER_WALLET", "ledger.entry.posted 1 CREDIT 3000 PAYMENT");
        assertThat(of(alice, messages).get(4).data().get("transactionId").asString())
                .isEqualTo(capture.id().toString());
    }

    /** Somebody who adds up a merchant's entries must be able to tell that they belong together (ADR-0048). */
    @Test
    void anEventOnAPartNamesTheWholeAccount() {
        Account merchant = books.open(AccountType.MERCHANT, "INR");
        List<AccountId> parts =
                ledger.shareAmongParts(books.tenant, merchant.id(), 3).parts();
        books.fund(alice, 30_000);
        for (int i = 0; i < 30; i++) {
            ledger.post(books.transfer(alice, merchant, 1_000));
        }

        List<String> messages = messages();

        assertThat(messages).allSatisfy(EventSchemas::assertPublishable);
        List<EventEnvelope<JsonNode>> ofParts = messages.stream()
                .map(codec::read)
                .filter(event -> event.data().has("partOf"))
                .toList();
        assertThat(ofParts)
                .filteredOn(event -> event.type().equals("ledger.account.opened"))
                .hasSize(2);
        assertThat(ofParts)
                .filteredOn(event -> event.type().equals("ledger.entry.posted"))
                .isNotEmpty();
        assertThat(ofParts).allSatisfy(event -> {
            assertThat(event.data().get("partOf").asString())
                    .isEqualTo(merchant.id().toString());
            assertThat(parts.subList(1, 3).toString()).contains(event.key());
        });
    }

    /** One event per committed entry, in each account's order, whichever strategy posts it. */
    @ParameterizedTest(name = "{0}")
    @EnumSource(PostingStrategyName.class)
    void concurrentPostingsGiveExactlyTheEventsOfTheirEntries(PostingStrategyName name) throws Exception {
        PostingStrategy strategy =
                strategies.stream().filter(s -> s.name() == name).findFirst().orElseThrow();
        books.fund(alice, 5_000);
        books.fund(bob, 5_000);
        List<Callable<String>> transfers = new ArrayList<>();
        for (int i = 0; i < 300; i++) {
            TransactionDraft draft = i % 2 == 0 ? books.transfer(alice, bob, 400) : books.transfer(bob, alice, 300);
            transfers.add(() -> {
                try {
                    strategy.post(draft);
                    return "posted";
                } catch (InsufficientFundsException | PostingContentionException e) {
                    return "refused";
                }
            });
        }

        List<String> outcomes = Together.run(16, transfers);

        List<EventEnvelope<JsonNode>> entries = messages().stream()
                .map(codec::read)
                .filter(event -> event.type().equals("ledger.entry.posted"))
                .toList();
        long posted = outcomes.stream().filter("posted"::equals).count();
        System.out.printf(
                "EVENTS %s: %d transfers posted, %d refused, %d entry events%n",
                name, posted, outcomes.size() - posted, entries.size());
        assertThat(posted).isPositive();
        assertThat(entries.stream().map(event -> event.data().get("entryId").asString()))
                .containsExactlyInAnyOrderElementsOf(jdbc.queryForList(
                        "SELECT id::text FROM entry WHERE tenant_id = ?", String.class, books.tenant.value()));
        Map<String, Long> last = new HashMap<>();
        for (EventEnvelope<JsonNode> entry : entries) {
            long seq = entry.data().get("accountSeq").asLong();
            assertThat(seq).as("next entry of %s", entry.key()).isEqualTo(last.getOrDefault(entry.key(), 0L) + 1);
            last.put(entry.key(), seq);
        }
    }

    @Test
    void refusalsAndRepeatedRequestsAnnounceNothing() {
        books.fund(alice, 1_000);
        assertThatThrownBy(() -> ledger.post(books.transfer(alice, bob, 1_001)))
                .isInstanceOf(InsufficientFundsException.class);
        IdempotencyKey key = new IdempotencyKey(UUID.randomUUID().toString());
        for (int i = 0; i < 3; i++) {
            handle(key, () -> ok(ledger.post(books.transfer(alice, bob, 100))));
        }
        // Posts first and is refused afterwards: the savepoint must take the events along.
        handle(new IdempotencyKey(UUID.randomUUID().toString()), () -> {
            ledger.post(books.transfer(alice, bob, 200));
            return ok(ledger.post(books.transfer(alice, bob, 5_000)));
        });

        assertThat(of(bob, messages()).stream().map(LedgerEventsIntegrationTest::summary))
                .containsExactly("ledger.account.opened CUSTOMER_WALLET", "ledger.entry.posted 1 CREDIT 100 TRANSFER");
    }

    /** The reason for the outbox: the ledger doesn't need Kafka to do its job. */
    @Test
    void whileKafkaIsDownTheLedgerKeepsPostingAndTheEventsComeLater() {
        books.fund(alice, 1_000);
        messages();
        pause(true);
        try {
            for (int i = 0; i < 5; i++) {
                ledger.post(books.transfer(alice, bob, 100));
            }
            assertThat(ledger.account(books.tenant, bob.id()).balance().ledger().amount())
                    .isEqualTo(500);
            await().atMost(Duration.ofSeconds(20)).until(() -> relay.lag().compareTo(Duration.ofSeconds(2)) > 0);
            assertThat(waiting()).isEqualTo(10);
        } finally {
            pause(false);
        }

        assertThat(of(bob, messages()).stream()
                        .filter(event -> event.type().equals("ledger.entry.posted"))
                        .map(EventEnvelope::id)
                        .distinct())
                .hasSize(5);
    }

    private void pause(boolean pause) {
        if (pause) {
            DockerClientFactory.lazyClient()
                    .pauseContainerCmd(kafka.getContainerId())
                    .exec();
        } else {
            DockerClientFactory.lazyClient()
                    .unpauseContainerCmd(kafka.getContainerId())
                    .exec();
        }
    }

    /** This tenant's messages, once the relay has nothing left to publish for it. */
    private List<String> messages() {
        await().atMost(Duration.ofSeconds(60)).until(() -> waiting() == 0);
        return TopicReader.readAll(kafka.getBootstrapServers(), EventTopics.LEDGER).stream()
                .filter(record -> codec.read(record.value()).tenantId().equals(books.tenant.value()))
                .peek(record -> assertThat(record.key())
                        .isEqualTo(codec.read(record.value()).key()))
                .map(record -> record.value())
                .toList();
    }

    private long waiting() {
        return jdbc.queryForObject(
                "SELECT count(*) FROM outbox WHERE published_at IS NULL AND tenant_id = ?",
                Long.class,
                books.tenant.value());
    }

    private List<EventEnvelope<JsonNode>> of(Account account, List<String> messages) {
        return messages.stream()
                .map(codec::read)
                .filter(event -> event.key().equals(account.id().toString()))
                .toList();
    }

    private static String summary(EventEnvelope<JsonNode> event) {
        JsonNode data = event.data();
        return switch (event.type()) {
            case "ledger.account.opened" ->
                event.type() + " " + data.get("accountType").asString();
            case "ledger.entry.posted" ->
                String.join(
                        " ",
                        event.type(),
                        data.get("accountSeq").toString(),
                        data.get("side").asString(),
                        data.get("amount").toString(),
                        data.get("transactionType").asString());
            default ->
                String.join(
                        " ",
                        event.type(),
                        data.get("status").asString(),
                        data.get("amount").toString());
        };
    }

    private void handle(IdempotencyKey key, Supplier<StoredResponse> work) {
        requests.handle(
                books.tenant,
                key,
                RequestFingerprint.of("POST /test", new byte[0]),
                work,
                refusal -> new StoredResponse(422, null, refusal.getMessage()));
    }

    private static StoredResponse ok(PostedTransaction posted) {
        return new StoredResponse(201, null, posted.id().toString());
    }

    private static Money rupees(long paise) {
        return Money.of(paise, "INR");
    }
}
