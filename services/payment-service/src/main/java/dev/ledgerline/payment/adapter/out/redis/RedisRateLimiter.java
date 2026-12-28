package dev.ledgerline.payment.adapter.out.redis;

import dev.ledgerline.payment.application.RateLimiter;
import dev.ledgerline.payment.domain.TenantId;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.distributed.proxy.optimization.Optimizations;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.ClientOptions.DisconnectedBehavior;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.SocketOptions;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.resource.ClientResources;
import io.lettuce.core.resource.Delay;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One token bucket per tenant in Redis, shared by all instances of this service.
 *
 * <p>While Redis can't be reached, each instance goes on with buckets of its own. A tenant can then
 * send as much to each instance as it otherwise may to all together. That is better than refusing
 * payments, and than having no limit.
 */
public final class RedisRateLimiter implements RateLimiter, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(RedisRateLimiter.class);
    private static final Duration KEEP_FULL_BUCKETS = Duration.ofSeconds(10);

    private final Settings settings;
    private final BucketConfiguration limit;
    private final Counter withoutRedis;
    private final ClientResources resources;
    private final RedisClient client;
    private final CountDownLatch firstAttempt = new CountDownLatch(1);
    private final AtomicBoolean reachable = new AtomicBoolean(true);
    private final AtomicLong pausedUntil = new AtomicLong(System.nanoTime());

    // Tenants come from verified tokens, so nobody can fill these with invented ones.
    private final Map<TenantId, BucketProxy> shared = new ConcurrentHashMap<>();
    private final Map<TenantId, Bucket> own = new ConcurrentHashMap<>();

    private volatile ProxyManager<byte[]> redis;
    private volatile boolean closed;

    /**
     * The limit, and where it is counted.
     *
     * @param burst how many requests a tenant may send at once after a quiet time
     * @param refill how many it may send in each {@code per}, in the long run
     * @param timeout how long a request waits for Redis
     * @param pause how long Redis is left alone after it didn't answer
     */
    public record Settings(URI redis, int burst, int refill, Duration per, Duration timeout, Duration pause) {

        /** Not the generated one: in production the URL contains a password. */
        @Override
        public String toString() {
            return "Settings[" + refill + " requests per " + per + ", " + burst + " at once]";
        }
    }

    /** Waits a moment for the connection, but the service also starts without Redis. */
    public RedisRateLimiter(Settings settings, MeterRegistry meters) {
        this.settings = settings;
        this.limit = BucketConfiguration.builder()
                .addLimit(bandwidth ->
                        bandwidth.capacity(settings.burst()).refillGreedy(settings.refill(), settings.per()))
                .build();
        this.withoutRedis = Counter.builder("payment.rate.limit.without.redis")
                .description("Requests that were only counted by the instance they came to")
                .register(meters);
        this.resources = ClientResources.builder()
                .reconnectDelay(Delay.constant(settings.pause()))
                .build();
        this.client = RedisClient.create(resources);
        client.setOptions(ClientOptions.builder()
                // Without a connection a command fails at once. By default it would wait for a new one.
                .disconnectedBehavior(DisconnectedBehavior.REJECT_COMMANDS)
                .socketOptions(
                        SocketOptions.builder().connectTimeout(settings.pause()).build())
                .build());
        connect();
        awaitFirstAttempt();
    }

    @Override
    public Optional<Duration> take(TenantId tenant) {
        ProxyManager<byte[]> connected = redis;
        if (connected != null && System.nanoTime() - pausedUntil.get() >= 0) {
            try {
                ConsumptionProbe answer = shared.computeIfAbsent(tenant, id -> sharedBucket(connected, id))
                        .tryConsumeAndReturnRemaining(1);
                if (reachable.compareAndSet(false, true)) {
                    LOG.info("Rate limits are counted in Redis again");
                }
                return waitingTime(answer);
            } catch (RuntimeException e) { // whatever it is, it must not stop payments
                pausedUntil.set(System.nanoTime() + settings.pause().toNanos());
                unreachable(e);
            }
        }
        withoutRedis.increment();
        return waitingTime(own.computeIfAbsent(tenant, _ -> ownBucket()).tryConsumeAndReturnRemaining(1));
    }

    @Override
    public void close() {
        closed = true;
        client.shutdown(Duration.ZERO, settings.pause());
        var _ = resources.shutdown(0, settings.pause().toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Tries until it works. From then on Lettuce looks after the connection. */
    private void connect() {
        var _ = client.connectAsync(ByteArrayCodec.INSTANCE, RedisURI.create(settings.redis()))
                .thenApply(connection -> Bucket4jLettuce.casBasedBuilder(connection)
                        .requestTimeout(settings.timeout())
                        .expirationAfterWrite(
                                ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(KEEP_FULL_BUCKETS))
                        .build())
                .whenComplete((connected, failure) -> {
                    if (failure == null) {
                        redis = connected;
                    } else if (!closed) {
                        unreachable(failure);
                        var _ = resources
                                .eventExecutorGroup()
                                .schedule(this::connect, settings.pause().toMillis(), TimeUnit.MILLISECONDS);
                    }
                    firstAttempt.countDown();
                });
    }

    private void awaitFirstAttempt() {
        try {
            var _ = firstAttempt.await(settings.pause().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void unreachable(Throwable why) {
        if (reachable.compareAndSet(true, false)) {
            LOG.warn("Redis doesn't answer, so each instance counts requests on its own", why);
        }
    }

    /**
     * Requests of one tenant that arrive together are counted together. Otherwise each would try to
     * change the same bucket, and all but one would have to try again.
     */
    private BucketProxy sharedBucket(ProxyManager<byte[]> connected, TenantId tenant) {
        // The limit is part of the name, because Redis keeps the limit a bucket was made with.
        String name = "payment:rate:%d:%d:%s:%s".formatted(settings.burst(), settings.refill(), settings.per(), tenant);
        return connected
                .builder()
                .withOptimization(Optimizations.batching())
                .build(name.getBytes(StandardCharsets.UTF_8), () -> limit);
    }

    private Bucket ownBucket() {
        return Bucket.builder().addLimit(limit.getBandwidths()[0]).build();
    }

    private static Optional<Duration> waitingTime(ConsumptionProbe answer) {
        return answer.isConsumed() ? Optional.empty() : Optional.of(Duration.ofNanos(answer.getNanosToWaitForRefill()));
    }
}
