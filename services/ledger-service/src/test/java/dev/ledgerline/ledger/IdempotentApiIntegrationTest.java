package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Stage 3 acceptance over HTTP: retrying any write 50 times at once has exactly one effect. */
@LedgerIntegrationTest
class IdempotentApiIntegrationTest {

    private static final int RETRIES = 50;

    @Value("${local.server.port}")
    private int port;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JsonMapper json;

    private UUID tenant;
    private RestClient http;
    private String alice;
    private String bob;

    @BeforeEach
    void setUp() {
        tenant = TenantScope.current().orElseThrow();
        http = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
        String clearing = open("PSP_CLEARING");
        alice = open("CUSTOMER_WALLET");
        bob = open("CUSTOMER_WALLET");
        assertThat(send(newKey(), "/v1/transactions", """
                        {"type": "TOP_UP", "entries": [
                          {"accountId": "%s", "side": "DEBIT", "amount": 100000, "currency": "INR"},
                          {"accountId": "%s", "side": "CREDIT", "amount": 100000, "currency": "INR"}]}
                        """.formatted(clearing, alice))
                        .getStatusCode()
                        .value())
                .isEqualTo(201);
    }

    @Test
    void fiftyConcurrentTransfersWithOneKeyMoveTheMoneyOnce() throws Exception {
        long before = count("ledger_transaction");

        ResponseEntity<String> response = sendFiftyTimes("transfer", "/v1/transfers", transfer(25_000));

        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(count("ledger_transaction") - before).isEqualTo(1);
        assertThat(account(alice).get("ledgerBalance").asLong()).isEqualTo(75_000);
        assertThat(account(bob).get("ledgerBalance").asLong()).isEqualTo(25_000);
        assertInvariants();
    }

    @Test
    void fiftyConcurrentPostingsWithOneKeyPostOnce() throws Exception {
        long before = count("ledger_transaction");

        ResponseEntity<String> response =
                sendFiftyTimes("post transaction", "/v1/transactions", """
                {"type": "ADJUSTMENT", "entries": [
                  {"accountId": "%s", "side": "DEBIT", "amount": 700, "currency": "INR"},
                  {"accountId": "%s", "side": "CREDIT", "amount": 700, "currency": "INR"}]}
                """.formatted(alice, bob));

        assertThat(parse(response).get("entries")).hasSize(2);
        assertThat(count("ledger_transaction") - before).isEqualTo(1);
        assertThat(account(bob).get("ledgerBalance").asLong()).isEqualTo(700);
        assertInvariants();
    }

    /** The fee makes every payment of a tenant write to the same account, whoever the merchant is. */
    @Test
    void fortyConcurrentPaymentsWithAFeeAllPost() throws Exception {
        String fees = open("FEE_REVENUE");
        List<String> merchants = List.of(open("MERCHANT"), open("MERCHANT"), open("MERCHANT"), open("MERCHANT"));
        List<Callable<ResponseEntity<String>>> payments = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String body = """
                    {"type": "PAYMENT", "entries": [
                      {"accountId": "%s", "side": "DEBIT", "amount": 1000, "currency": "INR"},
                      {"accountId": "%s", "side": "CREDIT", "amount": 980, "currency": "INR"},
                      {"accountId": "%s", "side": "CREDIT", "amount": 20, "currency": "INR"}]}
                    """.formatted(alice, merchants.get(i % 4), fees);
            payments.add(() -> send(newKey(), "/v1/transactions", body));
        }

        List<ResponseEntity<String>> answers = Together.run(40, payments);

        assertThat(answers).allMatch(answer -> answer.getStatusCode().value() == 201);
        assertThat(account(alice).get("ledgerBalance").asLong()).isEqualTo(60_000);
        assertThat(account(fees).get("ledgerBalance").asLong()).isEqualTo(800);
        for (String merchant : merchants) {
            assertThat(account(merchant).get("ledgerBalance").asLong()).isEqualTo(9_800);
        }
        assertInvariants();
    }

    @Test
    void fiftyConcurrentAccountOpeningsWithOneKeyOpenOneAccount() throws Exception {
        long before = count("account");

        ResponseEntity<String> response =
                sendFiftyTimes("open account", "/v1/accounts", "{\"type\": \"MERCHANT\", \"currency\": \"INR\"}");

        assertThat(response.getHeaders().getLocation())
                .hasPath("/v1/accounts/" + parse(response).get("id").asString());
        assertThat(count("account") - before).isEqualTo(1);
    }

    @Test
    void aWholeHoldLifecycleWithEveryStepRetriedFiftyTimes() throws Exception {
        String authorize = "{\"accountId\": \"%s\", \"amount\": 40000, \"currency\": \"INR\"}".formatted(alice);

        String captured = parse(sendFiftyTimes("authorize hold", "/v1/holds", authorize))
                .get("id")
                .asString();
        assertThat(account(alice).get("heldBalance").asLong()).isEqualTo(40_000);
        assertThat(count("hold")).isEqualTo(1);

        ResponseEntity<String> capture =
                sendFiftyTimes("capture hold", "/v1/holds/" + captured + "/capture", """
                {"type": "PAYMENT", "entries": [
                  {"accountId": "%s", "side": "DEBIT", "amount": 40000, "currency": "INR"},
                  {"accountId": "%s", "side": "CREDIT", "amount": 40000, "currency": "INR"}]}
                """.formatted(alice, bob));
        assertThat(parse(capture).get("hold").get("status").asString()).isEqualTo("CAPTURED");
        assertThat(account(alice).get("availableBalance").asLong()).isEqualTo(60_000);
        assertThat(account(bob).get("ledgerBalance").asLong()).isEqualTo(40_000);

        String second = parse(send(newKey(), "/v1/holds", authorize)).get("id").asString();
        ResponseEntity<String> voided = sendFiftyTimes("void hold", "/v1/holds/" + second + "/void", "");
        assertThat(parse(voided).get("status").asString()).isEqualTo("VOIDED");
        assertThat(account(alice).get("availableBalance").asLong()).isEqualTo(60_000);
        assertInvariants();
    }

    @Test
    void aRefusalIsReplayedToo() throws Exception {
        ResponseEntity<String> response = sendFiftyTimes("refused transfer", "/v1/transfers", transfer(100_001));

        assertThat(response.getStatusCode().value()).isEqualTo(422);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(parse(response).get("type").asString()).isEqualTo("urn:ledgerline:problem:insufficient-funds");
        assertThat(parse(response).get("instance").asString()).isEqualTo("/v1/transfers");
        assertThat(parse(response).has("properties")).isFalse();
    }

    @Test
    void theSamePayloadWrittenDifferentlyIsStillARetry() {
        String key = newKey();
        ResponseEntity<String> first = send(key, "/v1/transfers", transfer(100));

        ResponseEntity<String> reordered = send("\"" + key + "\"", "/v1/transfers", """
                {"reference": null, "currency": "INR",
                 "amount": 100, "toAccountId": "%s", "fromAccountId": "%s"}
                """.formatted(bob, alice));

        assertThat(reordered.getStatusCode().value()).isEqualTo(201);
        assertThat(reordered.getBody()).isEqualTo(first.getBody());
        assertThat(replayed(reordered)).isTrue();
    }

    @Test
    void aKeyReusedForAnotherPayloadOrPathIs422() {
        String key = newKey();
        send(key, "/v1/transfers", transfer(100));

        for (ResponseEntity<String> reuse : List.of(
                send(key, "/v1/transfers", transfer(101)), send(key, "/v1/holds/" + UUID.randomUUID() + "/void", ""))) {
            assertThat(reuse.getStatusCode().value()).isEqualTo(422);
            assertThat(parse(reuse).get("type").asString()).isEqualTo("urn:ledgerline:problem:idempotency-key-reused");
        }
        assertThat(account(bob).get("ledgerBalance").asLong()).isEqualTo(100);
    }

    @Test
    void aWriteWithoutAUsableKeyIs400() {
        for (String bad : new String[] {null, "", "two words"}) {
            ResponseEntity<String> response = send(bad, "/v1/transfers", transfer(100));

            assertThat(response.getStatusCode().value()).as("key <%s>", bad).isEqualTo(400);
            assertThat(parse(response).get("type").asString())
                    .isEqualTo("urn:ledgerline:problem:idempotency-key-required");
        }
        assertThat(account(bob).get("ledgerBalance").asLong()).isZero();
    }

    /** Waits for the configured ledger.idempotency.max-wait, so this test takes a few seconds. */
    @Test
    void aDuplicateOfAStuckRequestGets409AndCanRetryLater() throws Exception {
        String key = newKey();
        try (Connection stuck = dataSource.getConnection()) {
            stuck.setAutoCommit(false);
            try (PreparedStatement claim = stuck.prepareStatement(
                    "INSERT INTO idempotency_key (tenant_id, key, request_hash, status, created_at, expires_at)"
                            + " VALUES (?, ?, decode(repeat('00', 32), 'hex'), 'IN_PROGRESS', now(), now())")) {
                claim.setObject(1, tenant);
                claim.setString(2, key);
                claim.executeUpdate();
            }

            ResponseEntity<String> duplicate = send(key, "/v1/transfers", transfer(100));

            assertThat(duplicate.getStatusCode().value()).isEqualTo(409);
            assertThat(duplicate.getHeaders().getFirst("Retry-After")).isEqualTo("1");
            assertThat(parse(duplicate).get("type").asString())
                    .isEqualTo("urn:ledgerline:problem:idempotency-key-in-use");
            stuck.rollback();
            stuck.setAutoCommit(true);
        }

        assertThat(send(key, "/v1/transfers", transfer(100)).getStatusCode().value())
                .isEqualTo(201);
        assertThat(account(bob).get("ledgerBalance").asLong()).isEqualTo(100);
    }

    /** Sends one request 50 times at once and checks that all 50 answers are the same one. */
    private ResponseEntity<String> sendFiftyTimes(String what, String path, String body) throws Exception {
        String key = newKey();
        List<ResponseEntity<String>> responses =
                Together.run(RETRIES, Collections.nCopies(RETRIES, () -> send(key, path, body)));

        long executed =
                responses.stream().filter(response -> !replayed(response)).count();
        long distinct = responses.stream()
                .map(r -> r.getStatusCode() + " " + r.getHeaders().getLocation() + " " + r.getBody())
                .distinct()
                .count();
        System.out.printf(
                "IDEMPOTENCY HTTP %s: %d concurrent retries, %d executed, %d replayed, %d distinct responses, status %s%n",
                what,
                RETRIES,
                executed,
                RETRIES - executed,
                distinct,
                responses.getFirst().getStatusCode().value());
        assertThat(executed).as("requests that did the work").isEqualTo(1);
        assertThat(distinct).as("distinct responses").isEqualTo(1);
        return responses.getFirst();
    }

    private String transfer(long amount) {
        return "{\"fromAccountId\": \"%s\", \"toAccountId\": \"%s\", \"amount\": %d, \"currency\": \"INR\"}"
                .formatted(alice, bob, amount);
    }

    private String open(String type) {
        ResponseEntity<String> response =
                send(newKey(), "/v1/accounts", "{\"type\": \"%s\", \"currency\": \"INR\"}".formatted(type));
        return parse(response).get("id").asString();
    }

    private JsonNode account(String id) {
        return json.readTree(http.get()
                .uri("/v1/accounts/" + id)
                .header("Authorization", LedgerTokens.of(tenant))
                .retrieve()
                .body(String.class));
    }

    private void assertInvariants() {
        JsonNode report = json.readTree(http.get()
                .uri("/v1/invariants")
                .header("Authorization", LedgerTokens.of(tenant))
                .retrieve()
                .body(String.class));
        assertThat(report.get("ok").asBoolean()).as("invariants: %s", report).isTrue();
    }

    private ResponseEntity<String> send(String key, String path, String body) {
        return http.post()
                .uri(path)
                .headers(headers -> {
                    headers.set("Authorization", LedgerTokens.of(tenant));
                    if (key != null) {
                        headers.set("Idempotency-Key", key);
                    }
                })
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .toEntity(String.class);
    }

    private JsonNode parse(ResponseEntity<String> response) {
        return json.readTree(response.getBody());
    }

    private static boolean replayed(ResponseEntity<String> response) {
        return "true".equals(response.getHeaders().getFirst("Idempotency-Replayed"));
    }

    private long count(String table) {
        Long rows = jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE tenant_id = ?", Long.class, tenant);
        return rows == null ? 0 : rows;
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
