package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.idempotency.RequestFingerprint;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.ledger.application.IdempotencyKeyInUseException;
import dev.ledgerline.ledger.application.IdempotencyKeyReusedException;
import dev.ledgerline.ledger.application.IdempotencyOptions;
import dev.ledgerline.ledger.application.IdempotencyStore;
import dev.ledgerline.ledger.application.IdempotentRequests;
import dev.ledgerline.ledger.application.IdempotentRequests.Reply;
import dev.ledgerline.ledger.application.InvariantVerifier;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.application.StoredResponse;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.tenant.Unscoped;
import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * {@link IdempotentRequests} against real Postgres: the promise "same key, same response, one
 * effect" under concurrency, crashes, refusals and expiry (invariant I6, ADR-0015).
 */
@LedgerIntegrationTest
class IdempotencyIntegrationTest {

    private static final IdempotencyOptions OPTIONS =
            new IdempotencyOptions(Duration.ofDays(7), Duration.ofSeconds(30));
    private static final RequestFingerprint TRANSFER = RequestFingerprint.of("POST /v1/transfers", new byte[] {1});
    private static final RequestFingerprint SOMETHING_ELSE =
            RequestFingerprint.of("POST /v1/transfers", new byte[] {2});

    @Autowired
    private LedgerService ledger;

    @Autowired
    private List<PostingStrategy> strategies;

    @Autowired
    private IdempotencyStore store;

    @Autowired
    private InvariantVerifier verifier;

    @Autowired
    private Clock clock;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    private final IdempotencyKey key = new IdempotencyKey(UUID.randomUUID().toString());
    private Books books;
    private Account alice;
    private Account bob;

    @BeforeEach
    void setUp() {
        books = new Books(ledger);
        alice = books.open(AccountType.CUSTOMER_WALLET, "INR");
        bob = books.open(AccountType.CUSTOMER_WALLET, "INR");
        books.fund(alice, 10_000);
    }

    /** Stage 3 acceptance, for every strategy. The HTTP version is in IdempotentApiIntegrationTest. */
    @ParameterizedTest(name = "{0}")
    @EnumSource(PostingStrategyName.class)
    void fiftyConcurrentRetriesHaveExactlyOneEffect(PostingStrategyName name) throws Exception {
        PostingStrategy strategy = strategy(name);
        IdempotentRequests requests = new IdempotentRequests(strategy, store, clock, OPTIONS);
        AtomicInteger runs = new AtomicInteger();

        List<Reply> replies = Together.run(
                50,
                Collections.nCopies(
                        50,
                        () -> requests.handle(
                                books.tenant,
                                key,
                                TRANSFER,
                                () -> {
                                    runs.incrementAndGet();
                                    return transfer(strategy, 100);
                                },
                                IdempotencyIntegrationTest::refused)));

        System.out.printf(
                "IDEMPOTENCY %s: 50 concurrent retries, %d executed, %d replayed, %d distinct responses%n",
                name,
                replies.stream().filter(reply -> !reply.replayed()).count(),
                replies.stream().filter(Reply::replayed).count(),
                replies.stream().map(Reply::response).distinct().count());
        assertThat(replies.stream().filter(reply -> !reply.replayed())).hasSize(1);
        assertThat(replies.stream().map(Reply::response).distinct()).hasSize(1);
        assertThat(runs.get()).as("the work ran once").isEqualTo(1);
        assertThat(ledgerBalance(bob)).isEqualTo(100);
        assertThat(verifier.verify(books.tenant).ok()).isTrue();
    }

    @Test
    void aKeyReusedForSomethingElseIsRefusedAndChangesNothing() {
        IdempotentRequests requests = requests(OPTIONS, clock);
        handle(requests, TRANSFER, () -> transfer(100));

        assertThatThrownBy(() -> handle(requests, SOMETHING_ELSE, () -> transfer(999)))
                .isInstanceOf(IdempotencyKeyReusedException.class);

        assertThat(ledgerBalance(bob)).isEqualTo(100);
        assertThat(handle(requests, TRANSFER, () -> transfer(100)).replayed())
                .as("the original answer survives")
                .isTrue();
    }

    @Test
    void keysBelongToOneTenant() {
        IdempotentRequests requests = requests(OPTIONS, clock);
        handle(requests, TRANSFER, () -> transfer(100));
        UUID other = UUID.randomUUID();

        Reply reply = Unscoped.call(() -> TenantScope.call(
                other,
                () -> requests.handle(
                        new TenantId(other),
                        key,
                        TRANSFER,
                        () -> new StoredResponse(201, null, "theirs"),
                        r -> refused(r))));

        assertThat(reply.replayed()).isFalse();
        assertThat(reply.response().body()).isEqualTo("theirs");
    }

    /** Otherwise a delayed duplicate could succeed after the client was told no. */
    @Test
    void aRefusalIsRememberedEvenIfTheRetryWouldSucceed() {
        IdempotentRequests requests = requests(OPTIONS, clock);
        Reply first = handle(requests, TRANSFER, () -> transfer(10_001));
        assertThat(first.response().status()).isEqualTo(422);
        books.fund(alice, 5_000);

        Reply retry = handle(requests, TRANSFER, () -> transfer(10_001));

        assertThat(retry).isEqualTo(new Reply(first.response(), true));
        assertThat(ledgerBalance(bob)).isZero();
    }

    /** Work that wrote something before the ledger refused it must not leave half an effect. */
    @Test
    void aRefusalUndoesWhatTheWorkAlreadyWrote() {
        IdempotentRequests requests = requests(OPTIONS, clock);

        Reply reply = handle(requests, TRANSFER, () -> {
            transfer(4_000);
            return transfer(7_000); // 6,000 left: refused
        });

        assertThat(reply.response().status()).isEqualTo(422);
        assertThat(ledgerBalance(alice)).isEqualTo(10_000);
        assertThat(ledgerBalance(bob)).isZero();
    }

    /** The database connection dies after the posting, before the commit: like a crash. */
    @Test
    void aCrashBeforeTheCommitLeavesNothingAndTheRetryDoesTheWork() {
        IdempotentRequests requests = requests(OPTIONS, clock);

        assertThatThrownBy(() -> handle(requests, TRANSFER, () -> {
                    StoredResponse response = transfer(100);
                    Integer backend = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                    owner.queryForObject("SELECT pg_terminate_backend(?)", Boolean.class, backend);
                    return response;
                }))
                .isInstanceOf(RuntimeException.class);
        assertThat(ledgerBalance(bob))
                .as("the posting went down with the crash")
                .isZero();

        Reply retry = handle(requests, TRANSFER, () -> transfer(100));

        assertThat(retry.replayed())
                .as("nothing was remembered, so the work runs")
                .isFalse();
        assertThat(ledgerBalance(bob)).isEqualTo(100);
    }

    @Test
    void aDuplicateGivesUpWaitingWhenTheOriginalTakesTooLong() throws Exception {
        IdempotentRequests patient = requests(OPTIONS, clock);
        IdempotentRequests hasty = requests(new IdempotencyOptions(Duration.ofDays(7), Duration.ofMillis(200)), clock);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        CompletableFuture<Reply> original = CompletableFuture.supplyAsync(() -> TenantScope.call(
                books.tenant.value(),
                () -> handle(patient, TRANSFER, () -> {
                    StoredResponse response = transfer(100);
                    started.countDown();
                    await(finish);
                    return response;
                })));
        await(started);

        assertThatThrownBy(() -> handle(hasty, TRANSFER, () -> transfer(100)))
                .isInstanceOf(IdempotencyKeyInUseException.class);

        finish.countDown();
        assertThat(original.get(30, TimeUnit.SECONDS).replayed()).isFalse();
        assertThat(handle(hasty, TRANSFER, () -> transfer(100)).replayed()).isTrue();
        assertThat(ledgerBalance(bob)).isEqualTo(100);
    }

    @Test
    void keysAreForgottenOnlyAfterTheirTimeToLive() {
        IdempotentRequests now = requests(OPTIONS, clock);
        handle(now, TRANSFER, () -> transfer(100));

        requests(OPTIONS, Clock.offset(clock, Duration.ofDays(6))).forgetExpired(10_000);
        assertThat(handle(now, TRANSFER, () -> transfer(100)).replayed()).isTrue();

        assertThat(requests(OPTIONS, Clock.offset(clock, Duration.ofDays(8))).forgetExpired(10_000))
                .isPositive();
        assertThat(handle(now, TRANSFER, () -> transfer(100)).replayed()).isFalse();
        assertThat(ledgerBalance(bob)).as("after the TTL it is a new request").isEqualTo(200);
    }

    /** Joining at the wrong isolation level would silently switch overdraft protection off. */
    @Test
    void aStrategyRefusesToJoinAnotherIsolationLevel() {
        PostingStrategy serializable = strategy(PostingStrategyName.SERIALIZABLE);
        PostingStrategy locks = strategy(PostingStrategyName.ORDERED_LOCKS);

        assertThatThrownBy(() -> locks.inTransaction(() -> transfer(serializable, 100)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("isolation level");
        assertThat(ledgerBalance(bob)).isZero();
    }

    private Reply handle(IdempotentRequests requests, RequestFingerprint fingerprint, Supplier<StoredResponse> work) {
        return requests.handle(books.tenant, key, fingerprint, work, IdempotencyIntegrationTest::refused);
    }

    private StoredResponse transfer(long amount) {
        return transfer(strategy(PostingStrategyName.ORDERED_LOCKS), amount);
    }

    private StoredResponse transfer(PostingStrategy strategy, long amount) {
        return new StoredResponse(
                201,
                null,
                strategy.post(books.transfer(alice, bob, amount)).id().toString());
    }

    private static StoredResponse refused(RuntimeException refusal) {
        return new StoredResponse(422, null, refusal.getMessage());
    }

    private IdempotentRequests requests(IdempotencyOptions options, Clock at) {
        return new IdempotentRequests(strategy(PostingStrategyName.ORDERED_LOCKS), store, at, options);
    }

    private PostingStrategy strategy(PostingStrategyName name) {
        return strategies.stream().filter(s -> s.name() == name).findFirst().orElseThrow();
    }

    private long ledgerBalance(Account account) {
        return ledger.account(books.tenant, account.id()).balance().ledger().amount();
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
