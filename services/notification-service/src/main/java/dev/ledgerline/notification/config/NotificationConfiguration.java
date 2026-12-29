package dev.ledgerline.notification.config;

import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.common.id.TimeOrderedIdGenerator;
import dev.ledgerline.messaging.config.InboxConfiguration;
import dev.ledgerline.notification.application.NotificationService;
import dev.ledgerline.notification.application.NotificationStore;
import dev.ledgerline.tenancy.config.TenancyConfiguration;
import java.time.Clock;
import org.apache.kafka.clients.admin.Admin;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaAdmin;

/** Wires the plain-Java application layer to its adapters. */
@Configuration(proxyBeanMethods = false)
@Import({TenancyConfiguration.class, InboxConfiguration.class})
class NotificationConfiguration {

    @Bean
    IdGenerator idGenerator(Clock clock) {
        return new TimeOrderedIdGenerator(clock);
    }

    @Bean
    NotificationService notificationService(NotificationStore store, IdGenerator ids) {
        return new NotificationService(store, ids);
    }

    /** For asking the broker how far our consumers are. */
    @Bean
    Admin kafkaAdminClient(KafkaAdmin admin) {
        return Admin.create(admin.getConfigurationProperties());
    }
}
