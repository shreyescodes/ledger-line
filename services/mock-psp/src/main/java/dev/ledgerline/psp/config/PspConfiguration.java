package dev.ledgerline.psp.config;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.id.TimeOrderedIdGenerator;
import dev.ledgerline.psp.adapter.out.webhook.HttpWebhooks;
import dev.ledgerline.psp.application.Later;
import dev.ledgerline.psp.application.PspSimulator;
import dev.ledgerline.psp.application.Settlements;
import dev.ledgerline.psp.application.Webhooks;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Wires the plain-Java simulator to its adapters. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PspProperties.class)
class PspConfiguration {

    @Bean
    IdGenerator idGenerator(Clock clock) {
        return new TimeOrderedIdGenerator(clock);
    }

    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService timer() {
        return Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("later").factory());
    }

    /** One thread keeps the time; each task then gets a virtual thread, so a slow one holds up nobody. */
    @Bean
    Later later(ScheduledExecutorService timer) {
        return (delay, task) -> {
            var _ = timer.schedule(
                    () -> Thread.ofVirtual().name("later-task").start(task), delay.toMillis(), TimeUnit.MILLISECONDS);
        };
    }

    @Bean
    HttpClient httpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    @Bean
    Webhooks webhooks(HttpClient http, JsonMapper json, Later later, Clock clock, PspProperties properties) {
        PspProperties.Webhook webhook = properties.webhook();
        if (webhook.url() == null) {
            return (event, delay) -> {};
        }
        return new HttpWebhooks(
                http,
                json,
                later,
                clock,
                new HttpWebhooks.Target(webhook.url(), webhook.secret(), webhook.maxAttempts(), webhook.firstPause()));
    }

    @Bean
    PspSimulator pspSimulator(Webhooks webhooks, Later later, IdGenerator ids, Clock clock, PspProperties properties) {
        // Looked up per call: ThreadLocalRandom.current() belongs to the thread that asks for it.
        return new PspSimulator(
                webhooks, later, ids, clock, () -> ThreadLocalRandom.current().nextLong(), properties.disputeFee());
    }

    @Bean
    Settlements settlements(PspSimulator psp, IdGenerator ids, Clock clock) {
        return new Settlements(psp, ids, clock);
    }
}
