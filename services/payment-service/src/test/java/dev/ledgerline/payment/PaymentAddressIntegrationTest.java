package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.START;
import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.payment.Shop.json;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.payment.domain.SystemAccount;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/** Payment addresses: whom they lead to, and that they never lead to anybody else (ADR-0033). */
@PaymentIntegrationTest
class PaymentAddressIntegrationTest {

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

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
    void moneyCanBeSentToAnAddress() {
        var _ = shop.register("bob@acme", shop.bob);

        JsonNode payment = json(payTo("Bob@Acme", Shop.newKey()));

        assertThat(payment.get("payeeAccountId").asString()).isEqualTo(shop.bob.toString());
        shop.awaitStatus(id(payment), "COMPLETED");
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + 1_000);
    }

    @Test
    void anUnknownAddressIsRefusedAndStaysRefusedForThatRequest() {
        String key = Shop.newKey();
        HttpResponse<String> refused = payTo("nobody@acme", key);
        assertThat(refused.statusCode()).isEqualTo(404);
        assertThat(json(refused).get("type").asString()).isEqualTo("urn:ledgerline:problem:unknown-address");

        var _ = shop.register("nobody@acme", shop.bob);

        assertThat(payTo("nobody@acme", key).body()).isEqualTo(refused.body());
        assertThat(payTo("nobody@acme", Shop.newKey()).statusCode()).isIn(201, 202);
    }

    @Test
    void aRetryPaysTheSameAccountEvenIfTheAddressIsGone() {
        UUID address = id(json(shop.register("bob@acme", shop.bob)));
        String key = Shop.newKey();
        HttpResponse<String> first = payTo("bob@acme", key);
        assertThat(shop.delete("/v1/payment-addresses/" + address)).isEqualTo(204);

        assertThat(payTo("bob@acme", key).body()).isEqualTo(first.body());
        assertThat(payTo("bob@acme", Shop.newKey()).statusCode()).isEqualTo(404);
    }

    @Test
    void aPaymentGoesToAnAccountOrToAnAddressButNotToBoth() {
        var _ = shop.register("bob@acme", shop.bob);
        String both = """
                {"type":"P2P","payerAccountId":"%s","payeeAccountId":"%s","payeeAddress":"bob@acme",
                 "amount":1000,"currency":"INR"}""".formatted(shop.alice, shop.bob);

        assertThat(shop.post("/v1/payments", Shop.newKey(), both).statusCode()).isEqualTo(422);
    }

    @Test
    void registeringAgainChangesNothing() {
        HttpResponse<String> first = shop.register("bob@acme", shop.bob);
        HttpResponse<String> second = shop.register("BOB@acme", shop.bob);

        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(first.headers().firstValue("Location")).hasValue("/v1/payment-addresses/" + id(json(first)));
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(audited(id(json(first)))).isEqualTo(1);
    }

    @Test
    void anAddressNeverLeadsToSomebodyElse() {
        UUID address = id(json(shop.register("bob@acme", shop.bob)));
        assertThat(shop.register("bob@acme", shop.alice).statusCode()).isEqualTo(409);

        assertThat(shop.delete("/v1/payment-addresses/" + address)).isEqualTo(204);
        assertThat(shop.delete("/v1/payment-addresses/" + address)).isEqualTo(204);
        assertThat(shop.get("/v1/payment-addresses/" + address).statusCode()).isEqualTo(404);

        assertThat(shop.register("bob@acme", shop.alice).statusCode())
                .as("somebody else, after it was given up")
                .isEqualTo(409);
        HttpResponse<String> back = shop.register("bob@acme", shop.bob);
        assertThat(back.statusCode()).as("its owner").isEqualTo(200);
        assertThat(id(json(back))).isEqualTo(address);
        assertThat(payTo("bob@acme", Shop.newKey()).statusCode()).isIn(201, 202);
        assertThat(audited(address)).as("registered, given up, taken back").isEqualTo(3);
    }

    @Test
    void ofManyWhoWantTheSameAddressOneGetsIt() throws Exception {
        List<Callable<HttpResponse<String>>> requests = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            UUID account = i % 2 == 0 ? shop.alice : shop.bob;
            requests.add(() -> shop.register("popular@acme", account));
        }
        List<HttpResponse<String>> responses = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Future<HttpResponse<String>> response : threads.invokeAll(requests)) {
                responses.add(response.get());
            }
        }

        assertThat(responses)
                .extracting(HttpResponse::statusCode)
                .containsOnlyOnce(201)
                .containsOnly(201, 200, 409);
        assertThat(responses.stream().filter(response -> response.statusCode() != 409))
                .hasSize(10)
                .extracting(response -> json(response).get("accountId").asString())
                .hasSize(10)
                .allSatisfy(account -> assertThat(account).isEqualTo(winner(responses)));
    }

    @Test
    void anotherTenantCanHaveTheSameAddress() {
        Shop other = new Shop(ledger, port);
        UUID mine = id(json(shop.register("bob@acme", shop.bob)));

        assertThat(other.register("bob@acme", other.bob).statusCode()).isEqualTo(201);
        assertThat(other.get("/v1/payment-addresses/" + mine).statusCode()).isEqualTo(404);
        assertThat(other.delete("/v1/payment-addresses/" + mine)).isEqualTo(404);
        assertThat(shop.get("/v1/payment-addresses/" + mine).statusCode()).isEqualTo(200);
    }

    @Test
    void listsTheAddressesOfAnAccountThatAreInUse() {
        UUID old = id(json(shop.register("bobby@acme", shop.bob)));
        var _ = shop.register("bob@acme", shop.bob);
        var _ = shop.register("alice@acme", shop.alice);
        var _ = shop.delete("/v1/payment-addresses/" + old);

        JsonNode items =
                json(shop.get("/v1/payment-addresses?accountId=" + shop.bob)).get("items");

        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("address").asString()).isEqualTo("bob@acme");
    }

    @Test
    void onlyCustomersAndMerchantsHaveAddresses() {
        UUID system = ledger.systemAccount(shop.tenant, SystemAccount.PSP_CLEARING, CurrencyCode.of("INR"));
        UUID othersAccount = new Shop(ledger, port).bob;

        assertThat(shop.register("till@acme", system).statusCode()).isEqualTo(422);
        assertThat(shop.register("till@acme", UUID.randomUUID()).statusCode()).isEqualTo(422);
        assertThat(shop.register("till@acme", othersAccount).statusCode()).isEqualTo(422);
        assertThat(shop.register("till@acme", shop.chai).statusCode()).isEqualTo(201);
    }

    @Test
    void whileTheLedgerIsDownTheClientIsToldToTryAgain() {
        ledger.failAfter(0, FakeLedger.Fault.UNAVAILABLE);

        assertThat(shop.register("bob@acme", shop.bob).statusCode()).isEqualTo(503);
        assertThat(shop.register("bob@acme", shop.bob).statusCode()).isEqualTo(201);
    }

    /** It can be a phone number, so it may only be where it is needed. */
    @Test
    void theAddressIsStoredInOnePlaceOnly() {
        String phone = "98765%05d".formatted(Math.abs(shop.tenant.value().getLeastSignificantBits() % 100_000));
        var _ = shop.register(phone + "@acme", shop.bob);
        shop.awaitStatus(id(json(payTo(phone + "@acme", Shop.newKey()))), "COMPLETED");
        var _ = payTo(phone + "@nobody", Shop.newKey());
        for (String handle : List.of("@acme", "@nobody")) {
            var _ = shop.post("/v1/collect-requests", Shop.newKey(), """
                    {"payeeAccountId":"%s","payerAddress":"%s","amount":1000,"currency":"INR"}""".formatted(shop.chai, phone + handle));
        }

        List<String> tables = jdbc.queryForList(
                "SELECT relname FROM pg_class WHERE relnamespace = 'public'::regnamespace AND relkind = 'r'",
                String.class);
        assertThat(tables).contains("payment", "payment_request", "collect_request", "outbox", "audit_log");
        assertThat(tables.stream().filter(table -> mentions(table, phone))).containsExactly("payment_address");
    }

    private boolean mentions(String table, String text) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT FROM %s t WHERE t::text LIKE ?)".formatted(table),
                Boolean.class,
                "%" + text + "%"));
    }

    private static String winner(List<HttpResponse<String>> responses) {
        return responses.stream()
                .filter(response -> response.statusCode() == 201)
                .map(response -> json(response).get("accountId").asString())
                .findFirst()
                .orElseThrow();
    }

    private long audited(UUID address) {
        Long entries = jdbc.queryForObject(
                "SELECT count(*) FROM audit_log WHERE tenant_id = ? AND target = ?",
                Long.class,
                shop.tenant.value(),
                "payment address " + address);
        return entries == null ? 0 : entries;
    }

    private HttpResponse<String> payTo(String address, String key) {
        return shop.post("/v1/payments", key, """
                {"type":"P2P","payerAccountId":"%s","payeeAddress":"%s","amount":1000,"currency":"INR"}""".formatted(shop.alice, address));
    }
}
