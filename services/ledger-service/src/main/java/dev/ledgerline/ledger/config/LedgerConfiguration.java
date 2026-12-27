package dev.ledgerline.ledger.config;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.id.TimeOrderedIdGenerator;
import dev.ledgerline.ledger.application.AccountStore;
import dev.ledgerline.ledger.application.HoldService;
import dev.ledgerline.ledger.application.HoldStore;
import dev.ledgerline.ledger.application.IdempotencyOptions;
import dev.ledgerline.ledger.application.IdempotencyStore;
import dev.ledgerline.ledger.application.IdempotentRequests;
import dev.ledgerline.ledger.application.InvariantQueries;
import dev.ledgerline.ledger.application.InvariantVerifier;
import dev.ledgerline.ledger.application.LedgerEvents;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.PostingOptions;
import dev.ledgerline.ledger.application.PostingStrategy;
import dev.ledgerline.ledger.application.PostingStrategyName;
import dev.ledgerline.ledger.application.StatementQuery;
import dev.ledgerline.messaging.EventTopics;
import dev.ledgerline.messaging.config.OutboxConfiguration;
import dev.ledgerline.security.TenantHeaderFilter;
import dev.ledgerline.tenancy.config.TenancyConfiguration;
import java.time.Clock;
import java.util.List;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Wires the plain-Java application layer to its adapters. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Import({TenancyConfiguration.class, OutboxConfiguration.class})
@EnableConfigurationProperties(LedgerProperties.class)
class LedgerConfiguration {

    @Bean
    TenantHeaderFilter tenantHeaderFilter() {
        return new TenantHeaderFilter();
    }

    @Bean
    IdGenerator idGenerator(Clock clock) {
        return new TimeOrderedIdGenerator(clock);
    }

    @Bean
    PostingOptions postingOptions(LedgerProperties properties) {
        return new PostingOptions(properties.posting().maxAttempts());
    }

    @Bean
    LedgerService ledgerService(
            AccountStore accounts,
            List<PostingStrategy> strategies,
            StatementQuery statements,
            LedgerEvents events,
            IdGenerator ids,
            Clock clock,
            LedgerProperties properties) {
        return new LedgerService(accounts, configured(strategies, properties), statements, events, ids, clock);
    }

    @Bean
    HoldService holdService(
            HoldStore holds,
            AccountStore accounts,
            List<PostingStrategy> strategies,
            LedgerEvents events,
            IdGenerator ids,
            Clock clock,
            LedgerProperties properties) {
        return new HoldService(holds, accounts, configured(strategies, properties), events, ids, clock);
    }

    /** Runs in the same strategy's transactions as the services above, so their work can join. */
    @Bean
    IdempotentRequests idempotentRequests(
            List<PostingStrategy> strategies, IdempotencyStore store, Clock clock, LedgerProperties properties) {
        IdempotencyOptions options = new IdempotencyOptions(
                properties.idempotency().ttl(), properties.idempotency().maxWait());
        return new IdempotentRequests(configured(strategies, properties), store, clock, options);
    }

    @Bean
    InvariantVerifier invariantVerifier(InvariantQueries queries, Clock clock) {
        return new InvariantVerifier(queries, clock);
    }

    /** Created at startup if it doesn't exist. Adding partitions later would move keys, so start with enough. */
    @Bean
    NewTopic ledgerEventsTopic(LedgerProperties properties) {
        return TopicBuilder.name(EventTopics.LEDGER)
                .partitions(properties.events().partitions())
                .replicas(properties.events().replicas())
                .build();
    }

    /** All three strategies are beans; this picks the one in use. Tests may call any of them. */
    private static PostingStrategy configured(List<PostingStrategy> strategies, LedgerProperties properties) {
        PostingStrategyName name = properties.posting().strategy();
        return strategies.stream()
                .filter(strategy -> strategy.name() == name)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no posting strategy named " + name));
    }
}
