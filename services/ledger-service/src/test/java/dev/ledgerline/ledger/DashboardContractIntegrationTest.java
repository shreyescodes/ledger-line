package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.testsupport.contract.DashboardContract;
import dev.ledgerline.testsupport.token.TokenIssuer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sends what the dashboard sends, and checks that the answers are what its contract promises (ADR-0046). */
@LedgerIntegrationTest
class DashboardContractIntegrationTest {

    @Autowired
    private LedgerService ledger;

    @LocalServerPort
    private int port;

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    private final DashboardContract contract = DashboardContract.of("ledger");

    @Test
    void everythingTheDashboardAsksForIsAnsweredAsPromised() throws Exception {
        Books books = new Books(ledger);
        Account alice = books.open(AccountType.CUSTOMER_WALLET, "INR");
        books.fund(alice, 100);
        books.fund(alice, 200);
        String account = "/v1/accounts/" + alice.id().value();

        assertThat(get(books, account).get("ledgerBalance").asLong()).isEqualTo(300);
        JsonNode first = get(books, account + "/entries").get("items").get(0);
        JsonNode rest = get(books, account + "/entries?after=" + first.get("accountSeq"));
        assertThat(rest.get("items")).as("the cursor").hasSize(1);
        assertThat(get(books, "/v1/transactions?reference=fund").get("items"))
                .as("the filter")
                .hasSize(2);
        assertThat(get(books, "/v1/transactions?reference=nothing").get("items"))
                .isEmpty();
        get(books, "/v1/invariants");

        Account merchant = books.open(AccountType.MERCHANT, "INR");
        ledger.shareAmongParts(books.tenant, merchant.id(), 3);
        assertThat(get(books, "/v1/accounts/" + merchant.id().value()).get("parts"))
                .as("the parts of a busy merchant")
                .hasSize(3);
        contract.assertEverythingChecked();
    }

    /** With the token that Keycloak gives an operator at the dashboard. */
    private JsonNode get(Books books, String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Tenant-Id", books.tenant.value().toString())
                .header(
                        "Authorization",
                        TokenIssuer.shared()
                                .token("ledger-service")
                                .scopes("ledger:read", "tenants:act")
                                .claim("azp", "ops-dashboard")
                                .claim("ledgerline_roles", List.of("dashboard-operator"))
                                .bearer())
                .build();
        HttpResponse<String> answer = http.send(request, HttpResponse.BodyHandlers.ofString());
        contract.check("GET", path, null, answer.statusCode(), answer.body());
        return JsonMapper.shared().readTree(answer.body());
    }
}
