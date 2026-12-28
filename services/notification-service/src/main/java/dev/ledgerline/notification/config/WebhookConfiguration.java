package dev.ledgerline.notification.config;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.notification.adapter.out.crypto.DerivedSecrets;
import dev.ledgerline.notification.adapter.out.http.AnyTarget;
import dev.ledgerline.notification.adapter.out.http.HttpWebhookSender;
import dev.ledgerline.notification.adapter.out.http.PublicInternetOnly;
import dev.ledgerline.notification.application.DeliveryDispatcher;
import dev.ledgerline.notification.application.DeliveryMeter;
import dev.ledgerline.notification.application.DeliveryOptions;
import dev.ledgerline.notification.application.DeliveryService;
import dev.ledgerline.notification.application.DeliveryStore;
import dev.ledgerline.notification.application.EndpointService;
import dev.ledgerline.notification.application.EndpointStore;
import dev.ledgerline.notification.application.TargetCheck;
import dev.ledgerline.notification.application.Transactions;
import dev.ledgerline.notification.application.WebhookBody;
import dev.ledgerline.notification.application.WebhookSecrets;
import dev.ledgerline.notification.application.WebhookSender;
import dev.ledgerline.notification.domain.RetryPlan;
import java.net.http.HttpClient;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;

/** Wires everything about webhooks to merchants. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WebhookProperties.class)
class WebhookConfiguration {

    static final String WORKERS = "webhookWorkers";

    @Bean
    WebhookSecrets webhookSecrets(WebhookProperties properties) {
        return new DerivedSecrets(properties.key());
    }

    @Bean
    TargetCheck targetCheck(WebhookProperties properties) {
        if (properties.allowAnyTarget()) {
            LoggerFactory.getLogger(WebhookConfiguration.class)
                    .warn("Webhooks may go anywhere, even into our own network. Never use this in production");
            return new AnyTarget();
        }
        return new PublicInternetOnly();
    }

    @Bean
    EndpointService endpointService(
            Transactions transactions,
            EndpointStore endpoints,
            WebhookSecrets secrets,
            TargetCheck targets,
            AuditTrail audit,
            IdGenerator ids,
            Clock clock,
            WebhookProperties properties) {
        return new EndpointService(
                transactions, endpoints, secrets, targets, audit, ids, clock, properties.endpointsPerAccount());
    }

    @Bean
    DeliveryService deliveryService(
            Transactions transactions,
            EndpointStore endpoints,
            DeliveryStore deliveries,
            WebhookBody bodies,
            AuditTrail audit,
            IdGenerator ids,
            Clock clock) {
        return new DeliveryService(transactions, endpoints, deliveries, bodies, audit, ids, clock);
    }

    @Bean
    HttpClient webhookClient(WebhookProperties properties) {
        return HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Bean
    WebhookSender webhookSender(
            HttpClient webhookClient, TargetCheck targets, Clock clock, WebhookProperties properties) {
        return new HttpWebhookSender(webhookClient, targets, properties.timeout(), clock);
    }

    /**
     * A virtual thread per webhook: they do nothing but wait for receivers. On shutdown, Spring closes
     * this first, which waits for the webhooks under way, and what they need after it.
     */
    @Bean(defaultCandidate = false)
    @DependsOn({"dataSource", "webhookClient"})
    @Qualifier(WORKERS)
    ExecutorService webhookWorkers() {
        return Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("webhook-", 0).factory());
    }

    @Bean
    DeliveryDispatcher deliveryDispatcher(
            Transactions transactions,
            DeliveryStore deliveries,
            EndpointStore endpoints,
            WebhookSecrets secrets,
            WebhookSender sender,
            DeliveryMeter meter,
            @Qualifier(WORKERS) ExecutorService workers,
            Clock clock,
            Traces traces,
            WebhookProperties properties) {
        return new DeliveryDispatcher(
                transactions,
                deliveries,
                endpoints,
                secrets,
                sender,
                meter,
                workers,
                () -> ThreadLocalRandom.current().nextLong(), // for jitter only; each thread has its own
                clock,
                traces,
                new DeliveryOptions(
                        properties.atOnce(),
                        properties.perEndpoint(),
                        properties.lease(),
                        properties.secretOverlap(),
                        new RetryPlan(properties.retries())));
    }
}
