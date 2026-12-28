package dev.ledgerline.security.config;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.security.JdbcAuditTrail;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/** For services with an {@code audit_log} table: {@code @Import} it. */
@Configuration(proxyBeanMethods = false)
public class AuditConfiguration {

    @Bean
    AuditTrail auditTrail(JdbcClient jdbc, Clock clock, @Value("${spring.application.name}") String service) {
        return new JdbcAuditTrail(jdbc, clock, service);
    }
}
