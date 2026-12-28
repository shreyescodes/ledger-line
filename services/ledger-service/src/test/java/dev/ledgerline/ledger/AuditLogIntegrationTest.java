package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.testsupport.audit.AuditLogTable;
import dev.ledgerline.testsupport.audit.AuditLogTable.Entry;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.token.TokenIssuer;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** Who changed what: every change through the API leaves one entry, and nothing else does (ADR-0031). */
@LedgerIntegrationTest
class AuditLogIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private AuditTrail audit;

    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    private UUID tenant;
    private AuditLogTable log;
    private RestClient http;

    @BeforeEach
    void setUp() {
        tenant = TenantScope.current().orElseThrow();
        log = new AuditLogTable(owner);
        http = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {})
                .build();
    }

    @Test
    void aChangeSaysWhoMadeItWithWhichRequest() {
        String wallet = id(post("/v1/accounts", newKey(), "{\"type\": \"CUSTOMER_WALLET\", \"currency\": \"INR\"}"));
        String clearing = id(post("/v1/accounts", newKey(), "{\"type\": \"PSP_CLEARING\", \"currency\": \"INR\"}"));
        String topUp = id(post("/v1/transactions", newKey(), topUp(clearing, wallet, 500)));
        String hold = id(post("/v1/holds", newKey(), """
                {"accountId": "%s", "amount": 100, "currency": "INR"}""".formatted(wallet)));
        assertThat(post("/v1/holds/" + hold + "/void", newKey(), null)
                        .getStatusCode()
                        .value())
                .isEqualTo(200);

        assertThat(log.of(tenant))
                .containsExactly(
                        asha("POST /v1/accounts", "account " + wallet),
                        asha("POST /v1/accounts", "account " + clearing),
                        asha("POST /v1/transactions", "transaction " + topUp),
                        asha("POST /v1/holds", "hold " + hold),
                        asha("POST /v1/holds/{holdId}/void", "hold " + hold));
    }

    @Test
    void whatChangesNothingLeavesNoEntry() {
        String key = newKey();
        String open = "{\"type\": \"CUSTOMER_WALLET\", \"currency\": \"INR\"}";
        String wallet = id(post("/v1/accounts", key, open));
        String other = id(post("/v1/accounts", newKey(), open));
        List<Entry> before = log.of(tenant);
        assertThat(before).hasSize(2);

        assertThat(id(post("/v1/accounts", key, open))).as("a retry").isEqualTo(wallet);
        assertThat(post("/v1/transfers", newKey(), """
                        {"fromAccountId": "%s", "toAccountId": "%s", "amount": 1, "currency": "INR"}""".formatted(wallet, other))
                        .getStatusCode()
                        .value())
                .as("a refusal")
                .isEqualTo(422);
        http.get()
                .uri("/v1/accounts/" + wallet)
                .header("Authorization", token())
                .retrieve()
                .toBodilessEntity();

        assertThat(log.of(tenant)).isEqualTo(before);
    }

    @Test
    void withoutARequestItWasTheServiceItself() {
        new TransactionTemplate(transactions).executeWithoutResult(_ -> audit.changed("something"));

        assertThat(log.of(tenant))
                .containsExactly(new Entry("ledger-service", "ledger-service", "ledger-service", "job", "something"));
    }

    @Test
    void anEntryIsNeverWithoutItsChange() {
        assertThatThrownBy(() -> audit.changed("something"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transaction");
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            audit.changed("something");
            transaction.setRollbackOnly();
        });

        assertThat(log.of(tenant)).isEmpty();
    }

    @Test
    void nobodyCanRewriteIt() {
        new TransactionTemplate(transactions).executeWithoutResult(_ -> audit.changed("something"));

        log.assertCanOnlyGrow();
    }

    private static Entry asha(String action, String target) {
        return new Entry("user-4711", "asha", "back-office", action, target);
    }

    private String token() {
        return TokenIssuer.shared()
                .token("ledger-service")
                .tenant(tenant)
                .claim("sub", "user-4711")
                .name("asha")
                .claim("azp", "back-office")
                .scopes(LedgerTokens.SCOPES)
                .bearer();
    }

    private ResponseEntity<String> post(String path, String key, String body) {
        RestClient.RequestBodySpec request = http.post()
                .uri(path)
                .header("Authorization", token())
                .header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON);
        return (body == null ? request : request.body(body)).retrieve().toEntity(String.class);
    }

    private static String id(ResponseEntity<String> response) {
        assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(201);
        return JsonMapper.shared().readTree(response.getBody()).get("id").asString();
    }

    private static String topUp(String clearing, String wallet, long amount) {
        return """
                {"type": "TOP_UP", "entries": [
                  {"accountId": "%s", "side": "DEBIT", "amount": %d, "currency": "INR"},
                  {"accountId": "%s", "side": "CREDIT", "amount": %d, "currency": "INR"}]}
                """.formatted(clearing, amount, wallet, amount);
    }

    private static String newKey() {
        return UUID.randomUUID().toString();
    }
}
