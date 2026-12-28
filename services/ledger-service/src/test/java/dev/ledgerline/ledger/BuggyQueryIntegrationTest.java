package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.security.CurrentTenant;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import dev.ledgerline.testsupport.tenant.WithoutTenant;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stage 7 acceptance from the outside: two endpoints with the mistakes that leak data in practice,
 * called with real tokens. Both answer as if the other tenant didn't exist (invariant I9, ADR-0028).
 */
@LedgerIntegrationTest
@WithoutTenant
@Import(BuggyQueryIntegrationTest.Buggy.class)
class BuggyQueryIntegrationTest {

    /** Mistakes on purpose. */
    @RestController
    static class Buggy {

        private final JdbcTemplate jdbc;

        Buggy(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        /** Forgets the tenant altogether. */
        @GetMapping("/v1/accounts/all")
        List<UUID> everybodysAccounts() {
            return jdbc.queryForList("SELECT id FROM account", UUID.class);
        }

        /** Believes the id in the URL, and never compares it with the caller's tenant. */
        @GetMapping("/v1/accounts/of/{tenant}")
        List<UUID> accountsOf(@PathVariable UUID tenant, @CurrentTenant UUID ignored) {
            return jdbc.queryForList("SELECT id FROM account WHERE tenant_id = ?", UUID.class, tenant);
        }
    }

    private final UUID a = UUID.randomUUID();
    private final UUID b = UUID.randomUUID();

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired
    private LedgerService ledger;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @Value("${local.server.port}")
    private int port;

    private UUID accountOfA;
    private UUID accountOfB;

    @BeforeEach
    void bothHaveAnAccount() {
        accountOfA = open(a);
        accountOfB = open(b);
    }

    @Test
    void aQueryWithoutATenantFindsOnlyTheCallersRows() throws Exception {
        assertThat(owner.queryForList("SELECT id FROM account", UUID.class))
                .as("the same query as somebody who may see everything")
                .contains(accountOfA, accountOfB);

        assertThat(get(a, "/v1/accounts/all")).containsExactly(accountOfA);
        assertThat(get(b, "/v1/accounts/all")).containsExactly(accountOfB);
    }

    @Test
    void askingForAnotherTenantFindsNothing() throws Exception {
        assertThat(get(a, "/v1/accounts/of/" + a)).containsExactly(accountOfA);
        assertThat(get(a, "/v1/accounts/of/" + b)).isEmpty();
    }

    private UUID open(UUID tenant) {
        return TenantScope.call(
                tenant,
                () -> new Books(ledger)
                        .open(AccountType.CUSTOMER_WALLET, "INR")
                        .id()
                        .value());
    }

    private List<UUID> get(UUID caller, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", LedgerTokens.of(caller))
                .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode ids = JsonMapper.shared().readTree(response.body());
        return StreamSupport.stream(ids.spliterator(), false)
                .map(id -> UUID.fromString(id.asString()))
                .toList();
    }
}
