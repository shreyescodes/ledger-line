package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.START;
import static dev.ledgerline.payment.Shop.id;
import static dev.ledgerline.payment.Shop.json;
import static dev.ledgerline.payment.Shop.status;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.testsupport.audit.AuditLogTable;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/** The end of the saga for payments the PSP never told us about: its settlement files do. */
@PaymentIntegrationTest
class SettlementIntegrationTest {

    private static final long AMOUNT = 10_000;
    private static final String NOT_YET = "{\"finding\":\"NOT_YET\"}";
    private static final String NEVER = "{\"finding\":\"NEVER\"}";

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private MovableClock clock;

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
        behaveAgain();
        ledger.clearFault();
        shop = new Shop(ledger, port);
    }

    @AfterEach
    void behaveAgain() {
        psp.behave();
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void aLineInTheFileCompletesThePayment() {
        UUID payment = escalated();

        JsonNode standing = json(shop.finding(payment, settled(AMOUNT)));

        assertThat(standing.get("status").asString())
                .as("the caller hears the end of it")
                .isEqualTo("COMPLETED");
        assertThat(standing.get("changed").asBoolean()).isTrue();
        assertThat(standing.get("ledgerTransactionId").asString()).isNotEmpty();
        assertThat(ledger.balance(shop.bob)).isEqualTo(START + AMOUNT);
        assertThat(ledger.held(shop.alice)).isZero();
        assertThat(json(shop.get(payment)).get("history").toString()).contains("confirmed by the settlement file");
        assertThat(unresolved()).isEmpty();
    }

    @Test
    void theSameLineAgainChangesNothing() {
        UUID payment = escalated();
        String transaction = json(shop.finding(payment, settled(AMOUNT)))
                .get("ledgerTransactionId")
                .asString();

        JsonNode again = json(shop.finding(payment, settled(AMOUNT)));

        assertThat(again.get("changed").asBoolean()).isFalse();
        assertThat(again.get("ledgerTransactionId").asString()).isEqualTo(transaction);
        assertThat(ledger.postings(payment.toString())).hasSize(1);
        assertThat(incidents(payment)).isEmpty();
    }

    @Test
    void settlingIsAuditedOnce() {
        UUID payment = escalated();

        for (int i = 0; i < 2; i++) {
            assertThat(shop.finding(payment, settled(AMOUNT)).statusCode()).isEqualTo(200);
        }

        assertThat(new AuditLogTable(jdbc).of(shop.tenant.value()))
                .extracting(AuditLogTable.Entry::action)
                .containsExactly("POST /v1/payments", "PUT /v1/payments/{paymentId}/settlement");
    }

    @Test
    void aLineForAnotherAmountIsNotBelieved() {
        UUID payment = escalated();

        JsonNode standing = json(shop.finding(payment, settled(AMOUNT - 1)));

        assertThat(standing.get("status").asString()).isEqualTo("PSP_UNKNOWN");
        assertThat(standing.get("changed").asBoolean()).isFalse();
        assertThat(incidents(payment)).containsExactly("CONTRADICTING_OUTCOME");
        assertThat(ledger.held(shop.alice)).isEqualTo(AMOUNT);
    }

    @Test
    void aLineForAPaymentThatFailedOpensAnIncident() {
        psp.onSubmit(order -> psp.execute(order, "DECLINED"));
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, AMOUNT));

        JsonNode standing = json(shop.finding(payment, settled(AMOUNT)));

        assertThat(standing.get("status").asString()).isEqualTo("COMPENSATED");
        assertThat(standing.get("changed").asBoolean()).isFalse();
        assertThat(incidents(payment)).containsExactly("CONTRADICTING_OUTCOME");
        assertThat(ledger.balance(shop.alice)).isEqualTo(START);
    }

    /** What the PSP says when it is asked once more counts for more than what its files leave out. */
    @ParameterizedTest(name = "{0}, and the PSP says {1}: {2}")
    @CsvSource({
        "NOT_YET, SUCCEEDED,  COMPLETED",
        "NOT_YET, DECLINED,   COMPENSATED",
        "NOT_YET, NOT_FOUND,  COMPENSATED",
        "NOT_YET, PROCESSING, PSP_UNKNOWN",
        "NOT_YET, ERROR,      PSP_UNKNOWN",
        "NEVER,   SUCCEEDED,  COMPLETED",
        "NEVER,   DECLINED,   COMPENSATED",
        "NEVER,   NOT_FOUND,  COMPENSATED",
        "NEVER,   PROCESSING, PSP_UNKNOWN",
        "NEVER,   ERROR,      COMPENSATED"
    })
    void withoutALineThePspIsAskedOnceMore(String finding, String answer, String expected) {
        UUID payment = escalated();
        switch (answer) {
            case "NOT_FOUND" -> psp.onStatus(_ -> FakePsp.NOT_FOUND);
            case "ERROR" -> psp.onStatus(_ -> FakePsp.ERROR);
            default -> {
                psp.behave();
                psp.execute(JsonNodes.order(payment, AMOUNT), answer);
            }
        }

        JsonNode standing = json(shop.finding(payment, finding.equals("NEVER") ? NEVER : NOT_YET));

        assertThat(standing.get("status").asString()).isEqualTo(expected);
        assertThat(standing.get("changed").asBoolean()).isEqualTo(!expected.equals("PSP_UNKNOWN"));
        assertThat(ledger.held(shop.alice)).isEqualTo(expected.equals("PSP_UNKNOWN") ? AMOUNT : 0);
        assertThat(ledger.balance(shop.bob)).isEqualTo(expected.equals("COMPLETED") ? START + AMOUNT : START);
        assertThat(incidents(payment)).isEmpty();
    }

    @Test
    void aFindingAboutAFinishedPaymentIsNoNews() {
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, AMOUNT));

        for (String finding : List.of(NOT_YET, NEVER, settled(AMOUNT))) {
            JsonNode standing = json(shop.finding(payment, finding));
            assertThat(standing.get("status").asString()).isEqualTo("COMPLETED");
            assertThat(standing.get("changed").asBoolean()).isFalse();
        }
        assertThat(incidents(payment)).isEmpty();
    }

    @Test
    void listsPaymentsWithoutAnOutcomePageByPage() {
        List<UUID> open = List.of(escalated(), escalated(), escalated());
        shop.pay("P2P", shop.alice, shop.bob, 1);

        List<UUID> found = new ArrayList<>();
        List<UUID> page = unresolved("?limit=2");
        while (!page.isEmpty()) {
            found.addAll(page);
            page = unresolved("?limit=2&after=" + page.getLast());
        }

        assertThat(found).containsExactlyElementsOf(open);
        assertThat(new Shop(ledger, port).get("/v1/payments/unresolved").body())
                .as("another tenant's")
                .isEqualTo("{\"items\":[]}");
    }

    @Test
    void findsAPaymentByThePspsReference() {
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, AMOUNT));

        JsonNode found = json(shop.get("/v1/payments?pspRef=psp_" + payment)).get("items");

        assertThat(found).hasSize(1);
        assertThat(id(found.get(0))).isEqualTo(payment);
        assertThat(json(shop.get("/v1/payments?pspRef=psp_other")).get("items")).isEmpty();
        assertThat(json(new Shop(ledger, port).get("/v1/payments?pspRef=psp_" + payment))
                        .get("items"))
                .as("for another tenant")
                .isEmpty();
    }

    @Test
    void refusesFindingsThatMakeNoSense() {
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, AMOUNT));

        assertThat(shop.finding(UUID.randomUUID(), NOT_YET).statusCode()).isEqualTo(404);
        assertThat(new Shop(ledger, port).finding(payment, NOT_YET).statusCode())
                .as("another tenant's payment")
                .isEqualTo(404);
        assertThat(shop.finding(payment, "{\"finding\":\"SETTLED\"}").statusCode())
                .isEqualTo(422);
        HttpResponse<String> fraction = shop.finding(
                payment, "{\"finding\":\"SETTLED\",\"pspRef\":\"p\",\"amount\":10000.5,\"currency\":\"INR\"}");
        assertThat(fraction.statusCode()).as("half a paisa").isEqualTo(400);
        assertThat(shop.finding(payment, "{}").statusCode()).isEqualTo(400);
    }

    /** A payment whose answer got lost, and that the saga gave up asking about. */
    private UUID escalated() {
        psp.onSubmit(_ -> FakePsp.ERROR);
        psp.onStatus(_ -> FakePsp.ERROR);
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, AMOUNT));
        assertThat(status(json(shop.get(payment)))).isEqualTo("PSP_UNKNOWN");
        clock.advance(Duration.ofMinutes(31));
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(20))
                .until(() -> json(shop.get(payment)).get("escalated").asBoolean());
        behaveAgain();
        return payment;
    }

    private List<UUID> unresolved() {
        return unresolved("");
    }

    private List<UUID> unresolved(String query) {
        List<UUID> ids = new ArrayList<>();
        json(shop.get("/v1/payments/unresolved" + query)).get("items").forEach(item -> ids.add(id(item)));
        return ids;
    }

    private List<String> incidents(UUID payment) {
        return jdbc.queryForList("SELECT kind FROM incident WHERE subject = ?", String.class, payment);
    }

    private static String settled(long amount) {
        return "{\"finding\":\"SETTLED\",\"pspRef\":\"psp_from_file\",\"amount\":%d,\"currency\":\"INR\"}"
                .formatted(amount);
    }
}
