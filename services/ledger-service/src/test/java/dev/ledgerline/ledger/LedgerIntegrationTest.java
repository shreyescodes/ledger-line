package dev.ledgerline.ledger;

import dev.ledgerline.testsupport.containers.PostgresWithAppRoleConfiguration;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import dev.ledgerline.testsupport.tenant.TenantPerTest;
import dev.ledgerline.testsupport.token.TokenIssuerConfiguration;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

/**
 * The whole service against a real Postgres, connected as the least-privilege app role. Each test
 * runs in the scope of a tenant of its own, as a request would. Every class using this shares one
 * Spring context and one container. There is no Kafka: events stay in
 * the outbox. {@link LedgerEventsIntegrationTest} covers the way to Kafka.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@RequiresDocker
@ExtendWith(TenantPerTest.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"messaging.outbox.relay-enabled=false", "spring.kafka.admin.auto-create=false"})
@Import({PostgresWithAppRoleConfiguration.class, TokenIssuerConfiguration.class})
public @interface LedgerIntegrationTest {}
