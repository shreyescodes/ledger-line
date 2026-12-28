package dev.ledgerline.payment.adapter.out.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.payment.adapter.out.redis.RedisRateLimiter.Settings;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.testsupport.containers.ContainerImages;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;

/** The limit holds for all instances together, and without Redis for each of them. */
@RequiresDocker
class RedisRateLimiterTest {

    private static final int BURST = 100;
    private static final Duration HOUR = Duration.ofHours(1); // so nothing is refilled during a test
    /** More than in production, for slow build machines. */
    private static final Duration TIMEOUT = Duration.ofMillis(500);

    private static GenericContainer<?> redis;

    private final TenantId tenant = new TenantId(UUID.randomUUID());
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final List<RedisRateLimiter> instances = new ArrayList<>();

    @BeforeAll
    static void startRedis() {
        redis = new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(6379);
        redis.start();
    }

    @AfterAll
    static void stopRedis() {
        redis.stop();
    }

    @AfterEach
    void closeAll() {
        instances.forEach(RedisRateLimiter::close);
    }

    /** Fails if requests that arrive together aren't counted together: then Redis is too slow for them. */
    @Test
    void allInstancesTogetherAllowExactlyTheBurst() throws Exception {
        List<RedisRateLimiter> three = List.of(instance(url()), instance(url()), instance(url()));
        three.forEach(limiter -> assertThat(limiter.take(new TenantId(UUID.randomUUID())))
                .as("the first request is slow")
                .isEmpty());

        assertThat(allowed(three, 3 * BURST)).isEqualTo(BURST);
        assertThat(uncounted())
                .as("requests that Redis was too slow for, with this many at once")
                .isZero();
    }

    @Test
    void oneTenantsRushIsNoOtherTenantsProblem() throws Exception {
        RedisRateLimiter limiter = instance(url());
        assertThat(allowed(List.of(limiter), 2 * BURST)).isEqualTo(BURST);

        assertThat(limiter.take(tenant)).isPresent();
        assertThat(limiter.take(new TenantId(UUID.randomUUID()))).isEmpty();
    }

    @Test
    void theBucketFillsUpAgain() {
        RedisRateLimiter limiter = add(new RedisRateLimiter(settings(url(), 1, Duration.ofMillis(500)), meters));
        assertThat(limiter.take(tenant)).isEmpty();

        assertThat(limiter.take(tenant))
                .hasValueSatisfying(wait -> assertThat(wait).isPositive().isLessThanOrEqualTo(Duration.ofMillis(500)));
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(limiter.take(tenant)).isEmpty());
    }

    @Test
    void withoutRedisEachInstanceHasItsOwnLimit() throws Exception {
        URI nobody = URI.create("redis://localhost:1");
        List<RedisRateLimiter> two = List.of(instance(nobody), instance(nobody));

        assertThat(allowed(two, 4 * BURST)).isEqualTo(2 * BURST);
        assertThat(uncounted()).isEqualTo(4 * BURST);
    }

    /** Worse than one that is away: every command would wait for its timeout. */
    @Test
    void aHangingRedisCostsLittleTimeAndIsUsedAgainAfterwards() {
        RedisRateLimiter limiter = instance(url());
        assertThat(limiter.take(tenant)).isEmpty();

        pause(true);
        long start = System.nanoTime();
        try {
            for (int i = 0; i < 1_000; i++) {
                assertThat(limiter.take(new TenantId(UUID.randomUUID()))).isEmpty();
            }
        } finally {
            pause(false);
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start))
                .as("1,000 requests with a timeout of half a second")
                .isLessThan(Duration.ofSeconds(5));
        assertThat(uncounted()).isEqualTo(1_000);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            double before = uncounted();
            assertThat(limiter.take(new TenantId(UUID.randomUUID()))).isEmpty();
            assertThat(uncounted()).as("counted in Redis again").isEqualTo(before);
        });
    }

    @Test
    void aRedisThatStartsLaterIsUsedFromThenOn() {
        GenericContainer<?> late = new GenericContainer<>(ContainerImages.REDIS).withExposedPorts(6379);
        late.start();
        int port = late.getFirstMappedPort();
        RedisRateLimiter limiter;
        try {
            late.getDockerClient().pauseContainerCmd(late.getContainerId()).exec();
            limiter = instance(URI.create("redis://" + late.getHost() + ":" + port));
            assertThat(limiter.take(tenant)).isEmpty();
            assertThat(uncounted()).isEqualTo(1);
            late.getDockerClient().unpauseContainerCmd(late.getContainerId()).exec();

            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                double before = uncounted();
                assertThat(limiter.take(new TenantId(UUID.randomUUID()))).isEmpty();
                assertThat(uncounted()).isEqualTo(before);
            });
        } finally {
            late.stop();
        }
    }

    @Test
    void thePasswordInTheUrlIsNeverPrinted() {
        assertThat(settings(URI.create("redis://:secret@redis:6379"), 1, HOUR).toString())
                .doesNotContain("secret");
    }

    /** Sends requests from many threads at once, to one instance after the other. */
    private long allowed(List<RedisRateLimiter> limiters, int requests) throws Exception {
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> answers = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                RedisRateLimiter limiter = limiters.get(i % limiters.size());
                answers.add(threads.submit(() -> limiter.take(tenant).isEmpty()));
            }
            long allowed = 0;
            for (Future<Boolean> answer : answers) {
                allowed += answer.get() ? 1 : 0;
            }
            return allowed;
        }
    }

    private RedisRateLimiter instance(URI url) {
        return add(new RedisRateLimiter(settings(url, BURST, HOUR), meters));
    }

    private RedisRateLimiter add(RedisRateLimiter limiter) {
        instances.add(limiter);
        return limiter;
    }

    private static Settings settings(URI url, int burst, Duration per) {
        return new Settings(url, burst, 1, per, TIMEOUT, Duration.ofSeconds(1));
    }

    private static URI url() {
        return URI.create("redis://" + redis.getHost() + ":" + redis.getFirstMappedPort());
    }

    private double uncounted() {
        return meters.get("payment.rate.limit.without.redis").counter().count();
    }

    private static void pause(boolean pause) {
        if (pause) {
            redis.getDockerClient().pauseContainerCmd(redis.getContainerId()).exec();
        } else {
            redis.getDockerClient().unpauseContainerCmd(redis.getContainerId()).exec();
        }
    }
}
