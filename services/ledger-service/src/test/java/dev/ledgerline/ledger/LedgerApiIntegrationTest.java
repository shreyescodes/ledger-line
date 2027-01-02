package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** The ledger's HTTP API, end to end: accounts, transfers, statements, refusals and tenant isolation. */
@LedgerIntegrationTest
class LedgerApiIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    private RestClient http;
    private final UUID tenant = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        http = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
    }

    @Test
    void openAccountReturnsItWithAZeroBalance() {
        ResponseEntity<JsonNode> response =
                post(tenant, "/v1/accounts", Map.of("type", "CUSTOMER_WALLET", "currency", "INR"));

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getLocation()).isNotNull();
        JsonNode body = response.getBody();
        assertThat(body.get("type").asString()).isEqualTo("CUSTOMER_WALLET");
        assertThat(body.get("currency").asString()).isEqualTo("INR");
        assertThat(body.get("ledgerBalance").asLong()).isZero();
    }

    @Test
    void transferMovesMoneyAndShowsUpOnBothStatements() {
        String clearing = open("PSP_CLEARING");
        String alice = open("CUSTOMER_WALLET");
        String bob = open("CUSTOMER_WALLET");
        fund(clearing, alice, 100_000);

        ResponseEntity<JsonNode> transfer = post(
                tenant,
                "/v1/transfers",
                Map.of(
                        "fromAccountId",
                        alice,
                        "toAccountId",
                        bob,
                        "amount",
                        25_000,
                        "currency",
                        "INR",
                        "reference",
                        "p2p-1"));

        assertThat(transfer.getStatusCode().value()).isEqualTo(201);
        assertThat(balance(alice)).isEqualTo(75_000);
        assertThat(balance(bob)).isEqualTo(25_000);
        JsonNode bobStatement = get(tenant, "/v1/accounts/" + bob + "/entries").getBody();
        assertThat(bobStatement.get("items")).hasSize(1);
        assertThat(bobStatement.get("items").get(0).get("side").asString()).isEqualTo("CREDIT");
        assertThat(bobStatement.get("items").get(0).get("reference").asString()).isEqualTo("p2p-1");
    }

    @Test
    void statementsPageThroughEveryEntryExactlyOnce() {
        String clearing = open("PSP_CLEARING");
        String alice = open("CUSTOMER_WALLET");
        for (int i = 1; i <= 7; i++) {
            fund(clearing, alice, i * 100L);
        }

        List<Long> seen = new ArrayList<>();
        Long cursor = 0L;
        int pages = 0;
        while (cursor != null) {
            JsonNode page = get(tenant, "/v1/accounts/" + alice + "/entries?limit=3&after=" + cursor)
                    .getBody();
            page.get("items").forEach(item -> seen.add(item.get("accountSeq").asLong()));
            cursor = page.get("nextCursor").isNull()
                    ? null
                    : page.get("nextCursor").asLong();
            pages++;
        }

        assertThat(pages).isEqualTo(3);
        assertThat(seen).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L);
    }

    /** A busy merchant shares its payments among balances, and to everybody else it stays one account (ADR-0048). */
    @Test
    void aMerchantGetsPartsOnRequest() {
        String clearing = open("PSP_CLEARING");
        String chai = open("MERCHANT");
        String alice = open("CUSTOMER_WALLET");

        ResponseEntity<JsonNode> shared = put("/v1/accounts/" + chai + "/parts", Map.of("parts", 4));
        for (int i = 0; i < 20; i++) {
            fund(clearing, chai, 100);
        }

        assertThat(shared.getStatusCode().value()).isEqualTo(200);
        assertThat(shared.getBody().get("parts")).hasSize(4);
        assertThat(balance(chai)).isEqualTo(2_000);
        for (ResponseEntity<JsonNode> refused : List.of(
                put("/v1/accounts/" + alice + "/parts", Map.of("parts", 4)),
                post(
                        tenant,
                        "/v1/transactions",
                        Map.of(
                                "type",
                                "CONSOLIDATION",
                                "entries",
                                List.of(
                                        Map.of("accountId", chai, "side", "DEBIT", "amount", 1, "currency", "INR"),
                                        Map.of(
                                                "accountId",
                                                shared.getBody()
                                                        .get("parts")
                                                        .get(1)
                                                        .asString(),
                                                "side",
                                                "CREDIT",
                                                "amount",
                                                1,
                                                "currency",
                                                "INR")))))) {
            assertThat(refused.getStatusCode().value()).isEqualTo(422);
        }
        assertThat(put("/v1/accounts/" + chai + "/parts", Map.of("parts", 17))
                        .getStatusCode()
                        .value())
                .isEqualTo(400);
    }

    @Test
    void anOverdraftIsRefusedAndChangesNothing() {
        String clearing = open("PSP_CLEARING");
        String alice = open("CUSTOMER_WALLET");
        String bob = open("CUSTOMER_WALLET");
        fund(clearing, alice, 1_000);

        ResponseEntity<JsonNode> response = post(
                tenant,
                "/v1/transfers",
                Map.of("fromAccountId", alice, "toAccountId", bob, "amount", 1_001, "currency", "INR"));

        assertThat(response.getStatusCode().value()).isEqualTo(422);
        assertThat(response.getBody().get("type").asString()).isEqualTo("urn:ledgerline:problem:insufficient-funds");
        assertThat(balance(alice)).isEqualTo(1_000);
        assertThat(balance(bob)).isZero();
    }

    @Test
    void anUnbalancedTransactionIsRefused() {
        String alice = open("CUSTOMER_WALLET");
        String bob = open("CUSTOMER_WALLET");

        ResponseEntity<JsonNode> response = post(
                tenant,
                "/v1/transactions",
                Map.of(
                        "type",
                        "ADJUSTMENT",
                        "entries",
                        List.of(
                                Map.of("accountId", alice, "side", "DEBIT", "amount", 100, "currency", "INR"),
                                Map.of("accountId", bob, "side", "CREDIT", "amount", 99, "currency", "INR"))));

        assertThat(response.getStatusCode().value()).isEqualTo(422);
        assertThat(response.getBody().get("type").asString()).isEqualTo("urn:ledgerline:problem:invalid-transaction");
    }

    @Test
    void aHoldReservesMoneyUntilItIsCaptured() {
        String clearing = open("PSP_CLEARING");
        String alice = open("CUSTOMER_WALLET");
        String chai = open("MERCHANT");
        String fees = open("FEE_REVENUE");
        fund(clearing, alice, 75_000);

        ResponseEntity<JsonNode> authorized = post(
                tenant,
                "/v1/holds",
                Map.of("accountId", alice, "amount", 40_000, "currency", "INR", "reference", "pay_e3a"));
        assertThat(authorized.getStatusCode().value()).isEqualTo(201);
        String hold = authorized.getBody().get("id").asString();
        assertThat(authorized.getHeaders().getLocation()).hasPath("/v1/holds/" + hold);
        assertThat(balances(alice)).containsExactly(75_000L, 40_000L, 35_000L); // DOMAIN.md E3.1

        ResponseEntity<JsonNode> captured = post(
                tenant,
                "/v1/holds/" + hold + "/capture",
                Map.of(
                        "type",
                        "PAYMENT",
                        "entries",
                        List.of(
                                Map.of("accountId", alice, "side", "DEBIT", "amount", 40_000, "currency", "INR"),
                                Map.of("accountId", chai, "side", "CREDIT", "amount", 39_200, "currency", "INR"),
                                Map.of("accountId", fees, "side", "CREDIT", "amount", 800, "currency", "INR"))));

        assertThat(captured.getStatusCode().value()).isEqualTo(201);
        assertThat(captured.getBody().get("hold").get("status").asString()).isEqualTo("CAPTURED");
        assertThat(captured.getBody().get("hold").get("transactionId").asString())
                .isEqualTo(captured.getBody().get("transaction").get("id").asString());
        assertThat(balances(alice)).containsExactly(35_000L, 0L, 35_000L); // DOMAIN.md E3.2
        assertThat(balances(chai)).containsExactly(39_200L, 0L, 39_200L);

        ResponseEntity<JsonNode> voided = post(tenant, "/v1/holds/" + hold + "/void", Map.of());
        assertThat(voided.getStatusCode().value()).isEqualTo(409);
        assertThat(voided.getBody().get("type").asString()).isEqualTo("urn:ledgerline:problem:hold-not-active");
        assertThat(get(tenant, "/v1/holds/" + hold).getBody().get("status").asString())
                .isEqualTo("CAPTURED");
        assertThat(get(UUID.randomUUID(), "/v1/holds/" + hold).getStatusCode().value())
                .as("another tenant's holds look like they don't exist")
                .isEqualTo(404);
    }

    @Test
    void anotherTenantCanNotSeeOrUseTheseAccounts() {
        String clearing = open("PSP_CLEARING");
        String alice = open("CUSTOMER_WALLET");
        String bob = open("CUSTOMER_WALLET");
        fund(clearing, alice, 1_000);
        UUID intruder = UUID.randomUUID();

        assertThat(get(intruder, "/v1/accounts/" + alice).getStatusCode().value())
                .isEqualTo(404);
        ResponseEntity<JsonNode> transfer = post(
                intruder,
                "/v1/transfers",
                Map.of("fromAccountId", alice, "toAccountId", bob, "amount", 500, "currency", "INR"));
        assertThat(transfer.getStatusCode().value()).isEqualTo(404);
        assertThat(balance(alice)).isEqualTo(1_000);
    }

    @Test
    void badRequestsAreRejectedBeforeTheLedger() {
        String alice = open("CUSTOMER_WALLET");
        String bob = open("CUSTOMER_WALLET");
        assertThat(post(
                                tenant,
                                "/v1/transfers",
                                Map.of("fromAccountId", alice, "toAccountId", bob, "amount", 0, "currency", "INR"))
                        .getStatusCode()
                        .value())
                .as("zero amount")
                .isEqualTo(400);
        assertThat(post(
                                tenant,
                                "/v1/transfers",
                                Map.of("fromAccountId", alice, "toAccountId", bob, "amount", 10.5, "currency", "INR"))
                        .getStatusCode()
                        .value())
                .as("half a paisa, which must not become 10")
                .isEqualTo(400);
        assertThat(post(
                                tenant,
                                "/v1/accounts",
                                Map.of("type", "CUSTOMER_WALLET", "currency", "INR", "holderRef", "Alice Smith"))
                        .getStatusCode()
                        .value())
                .as("holder refs are opaque ids, not names")
                .isEqualTo(400);
    }

    @Test
    void aTenantHasOneOfEachSystemAccountPerCurrency() throws Exception {
        List<Callable<String>> requests = Collections.nCopies(50, () -> systemAccount(tenant, "PSP_CLEARING", "INR"));

        List<String> found = Together.run(50, requests);

        assertThat(found).hasSize(50);
        assertThat(Set.copyOf(found)).as("all 50 got the same account").hasSize(1);
        assertThat(systemAccount(tenant, "PSP_CLEARING", "USD")).isNotIn(found);
        assertThat(systemAccount(tenant, "FEE_REVENUE", "INR")).isNotIn(found);
        assertThat(systemAccount(UUID.randomUUID(), "PSP_CLEARING", "INR")).isNotIn(found);
        ResponseEntity<JsonNode> second =
                post(tenant, "/v1/accounts", Map.of("type", "PSP_CLEARING", "currency", "INR"));
        assertThat(second.getStatusCode().value()).isEqualTo(409);
        assertThat(second.getBody().get("type").asString()).isEqualTo("urn:ledgerline:problem:system-account-exists");
    }

    @Test
    void aWalletIsNotASystemAccount() {
        ResponseEntity<JsonNode> response = put(tenant, "/v1/system-accounts/CUSTOMER_WALLET/INR");

        assertThat(response.getStatusCode().value()).isEqualTo(422);
    }

    private String systemAccount(UUID owner, String type, String currency) {
        ResponseEntity<JsonNode> response = put(owner, "/v1/system-accounts/" + type + "/" + currency);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody().get("type").asString()).isEqualTo(type);
        return response.getBody().get("id").asString();
    }

    @Test
    void theInvariantEndpointReportsHealthyBooks() {
        String clearing = open("PSP_CLEARING");
        String alice = open("CUSTOMER_WALLET");
        fund(clearing, alice, 5_000);

        JsonNode report = get(tenant, "/v1/invariants").getBody();

        assertThat(report.get("ok").asBoolean()).isTrue();
        JsonNode violations = report.get("violations");
        for (String check : List.of(
                "books_sum_to_zero",
                "balances_match_entries",
                "no_overdrawn_accounts",
                "held_matches_active_holds",
                "captures_within_holds")) {
            assertThat(violations.has(check)).as("report includes %s", check).isTrue();
            assertThat(violations.get(check).asLong()).as(check).isZero();
        }
    }

    private String open(String type) {
        return post(tenant, "/v1/accounts", Map.of("type", type, "currency", "INR"))
                .getBody()
                .get("id")
                .asString();
    }

    private void fund(String clearing, String account, long amount) {
        ResponseEntity<JsonNode> response = post(
                tenant,
                "/v1/transactions",
                Map.of(
                        "type",
                        "TOP_UP",
                        "entries",
                        List.of(
                                Map.of("accountId", clearing, "side", "DEBIT", "amount", amount, "currency", "INR"),
                                Map.of("accountId", account, "side", "CREDIT", "amount", amount, "currency", "INR"))));
        assertThat(response.getStatusCode().value()).isEqualTo(201);
    }

    /** Ledger, held, available. */
    private List<Long> balances(String account) {
        JsonNode body = get(tenant, "/v1/accounts/" + account).getBody();
        return List.of(
                body.get("ledgerBalance").asLong(),
                body.get("heldBalance").asLong(),
                body.get("availableBalance").asLong());
    }

    private long balance(String account) {
        return get(tenant, "/v1/accounts/" + account)
                .getBody()
                .get("ledgerBalance")
                .asLong();
    }

    private ResponseEntity<JsonNode> put(String path, Object body) {
        return http.put()
                .uri(path)
                .header("Authorization", LedgerTokens.of(tenant))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(JsonNode.class);
    }

    private ResponseEntity<JsonNode> post(UUID tenantId, String path, Object body) {
        return http.post()
                .uri(path)
                .header("Authorization", LedgerTokens.of(tenantId))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(JsonNode.class);
    }

    /** Without a body and without an idempotency key: a PUT is idempotent by itself. */
    private ResponseEntity<JsonNode> put(UUID tenantId, String path) {
        return http.put()
                .uri(path)
                .header("Authorization", LedgerTokens.of(tenantId))
                .retrieve()
                .toEntity(JsonNode.class);
    }

    private ResponseEntity<JsonNode> get(UUID tenantId, String path) {
        return http.get()
                .uri(path)
                .header("Authorization", LedgerTokens.of(tenantId))
                .retrieve()
                .toEntity(JsonNode.class);
    }
}
