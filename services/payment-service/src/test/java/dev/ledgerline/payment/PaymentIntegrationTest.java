package dev.ledgerline.payment;

import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import dev.ledgerline.testsupport.token.TokenIssuerConfiguration;
import dev.ledgerline.testsupport.trace.RecordedSpans;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * The whole service against a real Postgres, with a fake ledger, a fake PSP and a clock that tests
 * can move. All waiting times are short. Every class using this shares one Spring context.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@RequiresDocker
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "messaging.outbox.relay-enabled=false",
            "spring.kafka.admin.auto-create=false",
            "payment.api.patience=PT3S",
            "payment.saga.poll-interval=PT0.05S",
            "payment.collect.poll-interval=PT0.05S",
            "payment.gauges.interval=PT0.1S",
            "payment.saga.polling.first=PT0.05S",
            "payment.saga.polling.max=PT0.2S",
            "payment.saga.retry.first=PT0.05S",
            "payment.saga.retry.max=PT0.2S",
            "payment.psp.resilience.time-limit=PT0.4S",
            "payment.psp.resilience.first-pause=PT0.01S",
            "payment.psp.resilience.breaker.open-for=PT0.5S",
            // Nobody there, and more than any test sends. RateLimitIntegrationTest has a real Redis.
            "payment.rate-limit.redis=redis://localhost:1",
            "payment.rate-limit.burst=100000",
            "payment.rate-limit.refill=100000",
            "payment.webhooks.secrets=" + PspWebhooks.SECRET + "," + PspWebhooks.OLD_SECRET
        })
@Import({PostgresWithAppRoleConfiguration.class, TokenIssuerConfiguration.class, PaymentIntegrationTest.Fakes.class})
@interface PaymentIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    class Fakes {

        @Bean
        @Primary
        MovableClock movableClock() {
            return new MovableClock();
        }

        @Bean
        @Primary
        FakeLedger fakeLedger() {
            return new FakeLedger();
        }

        @Bean
        RecordedSpans recordedSpans() {
            return new RecordedSpans();
        }

        @Bean
        FakePsp fakePsp() {
            return new FakePsp();
        }

        @Bean
        DynamicPropertyRegistrar pspUrl(FakePsp psp) {
            return registry -> registry.add("payment.psp.url", psp::url);
        }
    }
}
