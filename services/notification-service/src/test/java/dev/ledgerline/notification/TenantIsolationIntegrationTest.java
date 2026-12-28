package dev.ledgerline.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.event.EventEnvelope;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.messaging.inbox.Inbox;
import dev.ledgerline.notification.application.DeliveryService;
import dev.ledgerline.notification.application.NotificationStore;
import dev.ledgerline.notification.domain.MerchantEvent;
import dev.ledgerline.notification.domain.Notification;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.tenant.TenantTables;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Stage 7 acceptance for notifications: tenant A can never read or change tenant B's data, even
 * through a query whose author forgot about tenants altogether (invariant I9, ADR-0028).
 */
@NotificationIntegrationTest
class TenantIsolationIntegrationTest {

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @Autowired
    private Inbox inbox;

    @Autowired
    private NotificationStore notifications;

    /** Connected as the service, so what these queries find is what a bug in the service would find. */
    @Autowired
    private JdbcTemplate service;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @Autowired
    private DeliveryService deliveries;

    @LocalServerPort
    private int port;

    private TenantTables tables;

    @BeforeEach
    void bothTenantsHaveRowsInEveryTable() {
        tables = new TenantTables(service, owner);
        for (UUID tenant : List.of(a, b)) {
            assertThat(inbox.once("test", event(tenant), () -> notifications.add(notification(tenant))))
                    .isTrue();
            Merchant merchant = new Merchant(port, tenant);
            var _ = merchant.register("http://localhost:1/hooks"); // nobody there
            TenantScope.run(tenant, () -> deliveries.announce(news(merchant)));
        }
    }

    @Test
    void aQueryThatForgetsTheTenantStillFindsOnlyItsOwnRows() {
        tables.assertReadsStayInside(a, b);
    }

    @Test
    void aStatementAimedAtAnotherTenantsRowsChangesNothing() {
        tables.assertWritesStayInside(a, b);
    }

    @Test
    void everyTableIsProtected() {
        tables.assertAllProtected();
    }

    /** The event says whose it is, and its effect can't be somebody else's. */
    @Test
    void anEventCanNotNotifyAnotherTenant() {
        assertThatThrownBy(() -> inbox.once("test", event(a), () -> notifications.add(notification(b))))
                .rootCause()
                .hasMessageContaining("row-level security");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE notification SET amount = 1",
                "DELETE FROM notification",
                "DELETE FROM inbox",
                "UPDATE webhook_endpoint SET url = 'https://elsewhere.example/'",
                "DELETE FROM webhook_endpoint",
                "UPDATE webhook_delivery SET body = '{}'",
                "DELETE FROM webhook_delivery"
            })
    void theServiceItselfMayNot(String sql) {
        assertThatThrownBy(() -> TenantScope.run(a, () -> service.execute(sql)))
                .rootCause()
                .hasMessageContaining("permission denied");
    }

    private static EventEnvelope<Map<String, String>> event(UUID tenant) {
        return new EventEnvelope<>(
                UUID.randomUUID(), "test.happened", 1, tenant, "key", Instant.parse("2026-11-02T09:30:00Z"), Map.of());
    }

    private static MerchantEvent news(Merchant merchant) {
        return new MerchantEvent(
                UUID.randomUUID(),
                merchant.tenant,
                "payment.completed",
                Instant.parse("2026-11-02T09:30:00Z"),
                null,
                merchant.account,
                Map.of());
    }

    private static Notification notification(UUID tenant) {
        return new Notification(
                UUID.randomUUID(),
                tenant,
                UUID.randomUUID(),
                Notification.Kind.MONEY_IN,
                Money.of(100, "INR"),
                UUID.randomUUID(),
                null,
                Instant.parse("2026-11-02T09:30:00Z"));
    }
}
