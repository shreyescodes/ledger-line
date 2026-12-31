package dev.ledgerline.payment.config;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.id.TimeOrderedIdGenerator;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.config.OutboxConfiguration;
import dev.ledgerline.observability.HandOver;
import dev.ledgerline.payment.adapter.in.web.WebhookVerifier;
import dev.ledgerline.payment.application.AccountCheck;
import dev.ledgerline.payment.application.AddressService;
import dev.ledgerline.payment.application.AddressStore;
import dev.ledgerline.payment.application.Backoff;
import dev.ledgerline.payment.application.ChargebackProcessor;
import dev.ledgerline.payment.application.ChargebackStore;
import dev.ledgerline.payment.application.CollectEvents;
import dev.ledgerline.payment.application.CollectService;
import dev.ledgerline.payment.application.CollectStore;
import dev.ledgerline.payment.application.Incidents;
import dev.ledgerline.payment.application.Ledger;
import dev.ledgerline.payment.application.PaymentChanges;
import dev.ledgerline.payment.application.PaymentDispatcher;
import dev.ledgerline.payment.application.PaymentEvents;
import dev.ledgerline.payment.application.PaymentMeter;
import dev.ledgerline.payment.application.PaymentSaga;
import dev.ledgerline.payment.application.PaymentService;
import dev.ledgerline.payment.application.PaymentStore;
import dev.ledgerline.payment.application.PaymentWatch;
import dev.ledgerline.payment.application.PspGateway;
import dev.ledgerline.payment.application.RequestStore;
import dev.ledgerline.payment.application.RiskCheck;
import dev.ledgerline.payment.application.SagaOptions;
import dev.ledgerline.payment.application.SettlementService;
import dev.ledgerline.payment.application.Transactions;
import dev.ledgerline.payment.application.UnknownPayments;
import dev.ledgerline.payment.application.WebhookEvents;
import dev.ledgerline.payment.application.WebhookService;
import dev.ledgerline.tenancy.config.TenancyConfiguration;
import io.micrometer.observation.ObservationPredicate;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Import;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Wires the plain-Java application layer to its adapters. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Import({TenancyConfiguration.class, OutboxConfiguration.class})
@EnableConfigurationProperties(PaymentProperties.class)
class PaymentConfiguration {

    static final String WORKERS = "paymentWorkers";

    /**
     * The dashboard's live feed lasts as long as somebody watches. Counted as a request, it would be a
     * slow one several times a minute for each open dashboard, and page somebody (SLO payment-api-fast).
     */
    @Bean
    ObservationPredicate theFeedIsNoRequest() {
        return (_, context) -> !(context instanceof ServerRequestObservationContext request
                && request.getCarrier().getRequestURI().equals("/v1/payments/feed"));
    }

    @Bean
    IdGenerator idGenerator(Clock clock) {
        return new TimeOrderedIdGenerator(clock);
    }

    /** For jitter only. Looked up per call, because each thread has its own. */
    @Bean
    RandomGenerator randomGenerator() {
        return () -> ThreadLocalRandom.current().nextLong();
    }

    /**
     * A virtual thread per payment: they mostly wait for the ledger and the PSP. On shutdown, Spring
     * closes this first, which waits for the payments under way, and the DataSource after it.
     */
    @Bean(defaultCandidate = false)
    @DependsOn("dataSource")
    @Qualifier(WORKERS)
    ExecutorService paymentWorkers() {
        return HandOver.to(Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("payment-", 0).factory()));
    }

    /**
     * With virtual threads on, Spring Boot would run all fixed-delay jobs on one thread. Then a slow
     * broker would hold up the saga. This one has {@code spring.task.scheduling.pool.size} threads.
     */
    @Bean
    ThreadPoolTaskScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        return builder.build();
    }

    @Bean
    SagaOptions sagaOptions(PaymentProperties properties) {
        PaymentProperties.Saga saga = properties.saga();
        return new SagaOptions(
                saga.lease(),
                properties.psp().validity(),
                properties.psp().clockMargin(),
                saga.queueLimit(),
                saga.pollingBudget(),
                new Backoff(saga.polling().first(), saga.polling().max()),
                new Backoff(saga.retry().first(), saga.retry().max()));
    }

    @Bean
    PaymentChanges paymentChanges(
            Transactions transactions,
            PaymentStore payments,
            PaymentEvents events,
            Incidents incidents,
            PaymentMeter meter,
            Clock clock) {
        return new PaymentChanges(transactions, payments, events, incidents, meter, clock);
    }

    @Bean
    PaymentSaga paymentSaga(
            PaymentChanges changes,
            Ledger ledger,
            PspGateway psp,
            RiskCheck risk,
            RandomGenerator random,
            SagaOptions options) {
        return new PaymentSaga(changes, ledger, psp, risk, random, options);
    }

    @Bean
    PaymentDispatcher paymentDispatcher(
            PaymentStore payments,
            PaymentSaga saga,
            PaymentChanges changes,
            PspGateway psp,
            @Qualifier(WORKERS) ExecutorService workers,
            SagaOptions options,
            Traces traces,
            PaymentProperties properties) {
        return new PaymentDispatcher(
                payments,
                saga,
                changes,
                psp,
                workers,
                options,
                traces,
                properties.saga().background());
    }

    @Bean
    PaymentService paymentService(
            Transactions transactions,
            PaymentStore payments,
            AddressService addresses,
            RequestStore requests,
            PaymentDispatcher dispatcher,
            PaymentSaga saga,
            PaymentChanges changes,
            PaymentWatch watch,
            AuditTrail audit,
            IdGenerator ids,
            PaymentProperties properties) {
        return new PaymentService(
                transactions,
                payments,
                addresses,
                requests,
                dispatcher,
                saga,
                changes,
                watch,
                audit,
                ids,
                properties.merchantFeeBasisPoints());
    }

    @Bean
    AccountCheck accountCheck(Ledger ledger) {
        return new AccountCheck(ledger);
    }

    @Bean
    AddressService addressService(
            Transactions transactions,
            AddressStore addresses,
            AccountCheck accounts,
            PaymentChanges changes,
            AuditTrail audit,
            IdGenerator ids) {
        return new AddressService(transactions, addresses, accounts, changes, audit, ids);
    }

    @Bean
    CollectService collectService(
            Transactions transactions,
            CollectStore collects,
            RequestStore requests,
            AddressService addresses,
            AccountCheck accounts,
            PaymentService payments,
            CollectEvents events,
            PaymentChanges changes,
            AuditTrail audit,
            IdGenerator ids) {
        return new CollectService(
                transactions, collects, requests, addresses, accounts, payments, events, changes, audit, ids);
    }

    @Bean
    PaymentWatch paymentWatch(PaymentStore payments, PaymentProperties properties) {
        return new PaymentWatch(payments, properties.api().patience());
    }

    @Bean
    SettlementService settlementService(
            Transactions transactions,
            PaymentStore payments,
            PaymentChanges changes,
            PaymentSaga saga,
            PaymentDispatcher dispatcher,
            PaymentWatch watch,
            AuditTrail audit) {
        return new SettlementService(transactions, payments, changes, saga, dispatcher, watch, audit);
    }

    @Bean
    WebhookService webhookService(
            Transactions transactions,
            WebhookEvents events,
            PaymentStore payments,
            ChargebackStore chargebacks,
            PaymentChanges changes,
            PaymentDispatcher dispatcher,
            UnknownPayments unknown) {
        return new WebhookService(transactions, events, payments, chargebacks, changes, dispatcher, unknown);
    }

    @Bean
    ChargebackProcessor chargebackProcessor(
            Transactions transactions,
            ChargebackStore chargebacks,
            PaymentStore payments,
            Ledger ledger,
            PaymentChanges changes,
            RandomGenerator random,
            SagaOptions options,
            Traces traces) {
        return new ChargebackProcessor(transactions, chargebacks, payments, ledger, changes, random, options, traces);
    }

    @Bean
    WebhookVerifier webhookVerifier(PaymentProperties properties, Clock clock) {
        return new WebhookVerifier(
                properties.webhooks().secrets(), properties.webhooks().tolerance(), clock);
    }

    @Bean
    NewTopic paymentEventsTopic(PaymentProperties properties) {
        return TopicBuilder.name(EventTopics.PAYMENT)
                .partitions(properties.events().partitions())
                .replicas(properties.events().replicas())
                .build();
    }
}
