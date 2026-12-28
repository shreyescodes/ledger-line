package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.tenancy.EveryTenant;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.tenant.TenantTables;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Stage 7 acceptance for payments: tenant A can never read or change tenant B's data, even through a
 * query whose author forgot about tenants altogether (invariant I9, ADR-0028).
 */
@PaymentIntegrationTest
class TenantIsolationIntegrationTest {

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private MovableClock clock;

    @Autowired
    private CircuitBreakerRegistry breakers;

    /** Connected as the service, so what these queries find is what a bug in the service would find. */
    @Autowired
    private JdbcTemplate service;

    @Autowired
    private EveryTenant everyTenant;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @LocalServerPort
    private int port;

    private Shop a;
    private Shop b;
    private UUID paymentOfB;
    private TenantTables tables;

    @BeforeEach
    void bothTenantsHaveRowsInEveryTable() {
        psp.behave();
        ledger.clearFault();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        a = new Shop(ledger, port);
        b = new Shop(ledger, port);
        refundedAndChargedBack(a);
        paymentOfB = refundedAndChargedBack(b);
        // The same transitions for everybody.
        tables = new TenantTables(service, owner, "payment_state_rule");
    }

    @Test
    void aQueryThatForgetsTheTenantStillFindsOnlyItsOwnRows() {
        tables.assertReadsStayInside(a.tenant.value(), b.tenant.value());
    }

    @Test
    void aStatementAimedAtAnotherTenantsRowsChangesNothing() {
        tables.assertWritesStayInside(a.tenant.value(), b.tenant.value());
    }

    @Test
    void everyTableIsProtected() {
        tables.assertAllProtected();
    }

    @Test
    void anotherTenantsPaymentDoesNotExistForMe() {
        assertThat(b.get(paymentOfB).statusCode()).isEqualTo(200);
        assertThat(a.get(paymentOfB).statusCode()).isEqualTo(404);
        assertThat(a.refund(paymentOfB, Shop.newKey(), 1).statusCode()).isEqualTo(404);
    }

    @Test
    void aWebhookAboutNobodysPaymentIsShownToNobody() {
        UUID nobodys = UUID.randomUUID();
        webhook(a, PspWebhooks.updated(UUID.randomUUID(), nobodys, "SUCCEEDED", 1));

        assertThat(owner.queryForObject(
                        "SELECT count(*) FROM webhook_event WHERE payment_id = ? AND tenant_id IS NULL",
                        Long.class,
                        nobodys))
                .isOne();
        long seen = TenantScope.call(
                a.tenant.value(),
                () -> service.queryForObject(
                        "SELECT count(*) FROM webhook_event WHERE payment_id = ?", Long.class, nobodys));
        assertThat(seen).isZero();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE payment SET amount = amount + 1",
                "UPDATE payment SET tenant_id = tenant_id",
                "DELETE FROM payment",
                "INSERT INTO payment_transition (tenant_id, payment_id, to_state, cause, occurred_at)"
                        + " SELECT tenant_id, id, state, 'made up', now() FROM payment",
                "UPDATE payment_transition SET cause = 'nothing happened'",
                "DELETE FROM payment_transition",
                "DELETE FROM incident",
                "UPDATE payment_address SET account_id = gen_random_uuid()",
                "UPDATE payment_address SET address = 'mine@acme'",
                "DELETE FROM payment_address",
                "UPDATE collect_request SET amount = amount + 1",
                "DELETE FROM collect_request",
                "UPDATE payment_state_rule SET to_state = 'COMPLETED'",
                "SELECT * FROM outbox",
                "SELECT * FROM audit_log",
                "DELETE FROM audit_log",
                "ALTER TABLE payment DISABLE ROW LEVEL SECURITY",
                "SET ROLE jobs_user"
            })
    void theServiceItselfMayNot(String sql) {
        assertThatThrownBy(() -> TenantScope.run(a.tenant.value(), () -> service.execute(sql)))
                .rootCause()
                .hasMessageMatching("(?s).*(permission denied|must be owner).*");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE payment SET state = 'COMPLETED'",
                "UPDATE chargeback SET state = 'POSTED'",
                "UPDATE collect_request SET state = 'EXPIRED'",
                "SELECT * FROM payment_address",
                "DELETE FROM payment",
                "DELETE FROM incident",
                "UPDATE outbox SET payload = '{}'",
                "UPDATE payment_request SET response_status = 500"
            })
    void theJobsMayOnlyTakeWorkAndCleanUp(String sql) {
        assertThatThrownBy(() -> everyTenant.jdbc().sql(sql).update())
                .rootCause()
                .hasMessageContaining("permission denied");
    }

    /** Leaves a row in every table: the refund and the chargeback together are worth an incident (ADR-0022). */
    private UUID refundedAndChargedBack(Shop shop) {
        assertThat(shop.register("alice@acme", shop.alice).statusCode()).isEqualTo(201);
        assertThat(shop.post("/v1/collect-requests", Shop.newKey(), """
                {"payeeAccountId":"%s","payerAddress":"alice@acme","amount":1000,"currency":"INR"}""".formatted(shop.chai))
                        .statusCode())
                .isEqualTo(201);
        UUID payment = id(shop.pay("PAYMENT", null, shop.chai, 1_000));
        shop.awaitStatus(payment, "COMPLETED");
        assertThat(shop.refund(payment, Shop.newKey(), 1_000).statusCode()).isIn(201, 202);
        webhook(shop, PspWebhooks.chargeback(UUID.randomUUID(), UUID.randomUUID(), payment, 1_000, 10));
        await().until(() -> owner.queryForObject(
                        "SELECT count(*) FROM chargeback WHERE tenant_id = ? AND state <> 'RECEIVED'",
                        Long.class,
                        shop.tenant.value())
                > 0);
        return payment;
    }

    private void webhook(Shop shop, String body) {
        assertThat(shop.webhook(PspWebhooks.sign(body, clock), body)).isEqualTo(204);
    }
}
