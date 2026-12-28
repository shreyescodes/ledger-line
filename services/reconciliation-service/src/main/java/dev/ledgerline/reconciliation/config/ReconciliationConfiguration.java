package dev.ledgerline.reconciliation.config;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.id.TimeOrderedIdGenerator;
import dev.ledgerline.common.trace.Traces;
import dev.ledgerline.observability.HandOver;
import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.BreakStore;
import dev.ledgerline.reconciliation.application.DayRun;
import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.Inquiries;
import dev.ledgerline.reconciliation.application.ItemStore;
import dev.ledgerline.reconciliation.application.Ledger;
import dev.ledgerline.reconciliation.application.MatchService;
import dev.ledgerline.reconciliation.application.Payments;
import dev.ledgerline.reconciliation.application.PostingService;
import dev.ledgerline.reconciliation.application.PostingStore;
import dev.ledgerline.reconciliation.application.Psp;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.application.SettlementFiles;
import dev.ledgerline.reconciliation.application.TenantLock;
import dev.ledgerline.reconciliation.application.Transactions;
import dev.ledgerline.reconciliation.application.UnresolvedPayments;
import dev.ledgerline.reconciliation.domain.Matching;
import dev.ledgerline.tenancy.config.TenancyConfiguration;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/** Wires the plain-Java application layer to its adapters. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Import(TenancyConfiguration.class)
@EnableConfigurationProperties(ReconciliationProperties.class)
class ReconciliationConfiguration {

    private static final String REQUESTED_RUNS = "requestedRuns";

    @Bean
    IdGenerator idGenerator(Clock clock) {
        return new TimeOrderedIdGenerator(clock);
    }

    /**
     * Runs that somebody asked for over the API. On shutdown they are cut off, like by a crash: a run
     * can take long, and goes on where it stopped anyway.
     */
    @Bean(defaultCandidate = false, destroyMethod = "shutdownNow")
    @Qualifier(REQUESTED_RUNS)
    ExecutorService requestedRuns() {
        return HandOver.to(Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("requested-run-", 0).factory()));
    }

    /**
     * With virtual threads on, Spring Boot would run all jobs on one thread, and a long run would hold
     * up the resolutions.
     */
    @Bean
    ThreadPoolTaskScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        return builder.poolSize(2).build();
    }

    @Bean
    SettlementFiles settlementFiles(Psp psp, DayStore days, Transactions transactions) {
        return new SettlementFiles(psp, days, transactions);
    }

    @Bean
    Inquiries inquiries(Ledger ledger, Payments payments) {
        return new Inquiries(ledger, payments);
    }

    @Bean
    UnresolvedPayments unresolvedPayments(
            Payments payments, DayStore days, ItemStore items, ReconciliationProperties properties) {
        return new UnresolvedPayments(payments, days, items, properties.timingWindowDays());
    }

    @Bean
    MatchService matchService(
            Transactions transactions,
            ItemStore items,
            BreakStore breaks,
            PostingStore postings,
            IdGenerator ids,
            Clock clock,
            ReconciliationProperties properties) {
        Matching matching = new Matching(properties.timingWindowDays());
        return new MatchService(matching, transactions, items, breaks, postings, ids, clock);
    }

    @Bean
    PostingService postingService(
            Transactions transactions,
            PostingStore postings,
            ItemStore items,
            Ledger ledger,
            IdGenerator ids,
            Clock clock) {
        return new PostingService(transactions, postings, items, ledger, ids, clock);
    }

    @Bean
    BreakService breakService(
            Transactions transactions,
            BreakStore breaks,
            PostingStore postings,
            PostingService poster,
            Ledger ledger,
            AuditTrail audit,
            IdGenerator ids,
            Clock clock) {
        return new BreakService(transactions, breaks, postings, poster, ledger, audit, ids, clock);
    }

    @Bean
    ReconciliationService reconciliationService(
            DayStore days,
            Transactions transactions,
            TenantLock lock,
            DayRun run,
            Psp psp,
            @Qualifier(REQUESTED_RUNS) ExecutorService requestedRuns,
            Clock clock,
            Traces traces,
            ReconciliationProperties properties) {
        return new ReconciliationService(
                days, transactions, lock, run, psp, requestedRuns, clock, traces, properties.requireClosedDays());
    }
}
