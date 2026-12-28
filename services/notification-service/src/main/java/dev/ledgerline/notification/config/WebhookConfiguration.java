package dev.ledgerline.notification.config;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.notification.adapter.out.crypto.DerivedSecrets;
import dev.ledgerline.notification.adapter.out.http.AnyTarget;
import dev.ledgerline.notification.adapter.out.http.PublicInternetOnly;
import dev.ledgerline.notification.application.EndpointService;
import dev.ledgerline.notification.application.EndpointStore;
import dev.ledgerline.notification.application.TargetCheck;
import dev.ledgerline.notification.application.Transactions;
import dev.ledgerline.notification.application.WebhookSecrets;
import java.time.Clock;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires everything about webhooks to merchants. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WebhookProperties.class)
class WebhookConfiguration {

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
}
