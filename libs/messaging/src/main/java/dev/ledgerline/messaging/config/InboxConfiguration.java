package dev.ledgerline.messaging.config;

import dev.ledgerline.messaging.EventCodec;
import dev.ledgerline.messaging.MalformedEventException;
import dev.ledgerline.messaging.inbox.Inbox;
import dev.ledgerline.tenancy.EveryTenant;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.retrytopic.RetryTopicConfigurationSupport;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.util.backoff.FixedBackOff;

/**
 * For services that consume events: {@code @Import} it, create the {@code inbox} table in a
 * migration, and mark listeners with {@code @RetryableTopic}. It decides what a failure means
 * (ADR-0019):
 *
 * <ul>
 *   <li>The message itself is bad: straight to the dead-letter topic. Retrying can't fix it.
 *   <li>The database is down: wait and try the same message again, for as long as it takes. Every
 *       other message would fail as well, so moving on would only fill the dead-letter topic.
 *   <li>Anything else: through the retry topics, so one stubborn message doesn't hold up the rest,
 *       and to the dead-letter topic when they run out.
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(InboxProperties.class)
public class InboxConfiguration extends RetryTopicConfigurationSupport {

    private static final Duration DATABASE_RETRY_INTERVAL = Duration.ofSeconds(1);

    @Override
    protected void configureBlockingRetries(BlockingRetriesConfigurer blockingRetries) {
        blockingRetries
                .retryOn(
                        // No connection to begin with.
                        CannotCreateTransactionException.class,
                        // The connection died under a statement...
                        DataAccessResourceFailureException.class,
                        // ...and then the rollback failed too, which hides the exception above.
                        TransactionSystemException.class)
                .backOff(new FixedBackOff(DATABASE_RETRY_INTERVAL.toMillis(), FixedBackOff.UNLIMITED_ATTEMPTS));
    }

    @Override
    protected void manageNonBlockingFatalExceptions(List<Class<? extends Throwable>> fatalExceptions) {
        fatalExceptions.add(MalformedEventException.class);
    }

    @Bean
    @ConditionalOnMissingBean
    EventCodec eventCodec() {
        return new EventCodec();
    }

    @Bean
    Inbox inbox(
            JdbcClient jdbc,
            PlatformTransactionManager transactionManager,
            ObjectProvider<EveryTenant> everyTenant,
            Clock clock) {
        // Services that don't separate their roles yet use their own.
        EveryTenant jobs = everyTenant.getIfAvailable();
        return new Inbox(jdbc, transactionManager, jobs == null ? jdbc : jobs.jdbc(), clock);
    }

    @Bean
    InboxCleanupJob inboxCleanupJob(Inbox inbox, Clock clock, InboxProperties properties) {
        return new InboxCleanupJob(inbox, clock, properties);
    }
}
