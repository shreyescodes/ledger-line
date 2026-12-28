package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.id;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.testsupport.audit.AuditLogTable;
import dev.ledgerline.testsupport.audit.AuditLogTable.Entry;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/** Every payment that somebody asked for says who did (ADR-0031). */
@PaymentIntegrationTest
class AuditLogIntegrationTest {

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @LocalServerPort
    private int port;

    private Shop shop;

    @BeforeEach
    void open() {
        psp.behave();
        ledger.clearFault();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        shop = new Shop(ledger, port);
    }

    @Test
    void aPaymentAndItsRefundEachLeaveAnEntry() {
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        shop.awaitStatus(payment, "COMPLETED");

        assertThat(actions()).containsExactly("POST /v1/payments payment " + payment);

        UUID topUp = id(shop.pay("PAYMENT", null, shop.chai, 1_000));
        shop.awaitStatus(topUp, "COMPLETED");
        UUID refund = id(Shop.json(shop.refund(topUp, Shop.newKey(), 400)));

        assertThat(actions())
                .containsExactly(
                        "POST /v1/payments payment " + payment,
                        "POST /v1/payments payment " + topUp,
                        "POST /v1/payments/{paymentId}/refunds payment " + refund);
    }

    @Test
    void whatChangesNothingLeavesNoEntry() {
        String key = Shop.newKey();
        String body = Shop.body("P2P", shop.alice, shop.bob, 1_000);
        UUID payment = id(Shop.json(shop.post("/v1/payments", key, body)));
        assertThat(id(Shop.json(shop.post("/v1/payments", key, body)))).isEqualTo(payment);
        assertThat(shop.post("/v1/payments", Shop.newKey(), Shop.body("P2P", shop.alice, shop.alice, 1_000))
                        .statusCode())
                .as("a refusal")
                .isEqualTo(422);
        shop.awaitStatus(payment, "COMPLETED");
        assertThat(shop.finding(payment, "{\"finding\":\"NOT_YET\"}").statusCode())
                .isEqualTo(200);

        assertThat(actions()).containsExactly("POST /v1/payments payment " + payment);
    }

    @Test
    void nobodyCanRewriteIt() {
        var _ = shop.pay("P2P", shop.alice, shop.bob, 1_000);

        new AuditLogTable(owner).assertCanOnlyGrow();
    }

    private List<String> actions() {
        List<Entry> entries = new AuditLogTable(owner).of(shop.tenant.value());
        assertThat(entries).extracting(Entry::client).containsOnly("tests");
        return entries.stream()
                .map(entry -> entry.action() + " " + entry.target())
                .toList();
    }
}
