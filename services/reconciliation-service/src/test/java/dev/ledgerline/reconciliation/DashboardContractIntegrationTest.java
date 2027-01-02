package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.Company.unannounced;
import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.reconciliation.Company.Line;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.testsupport.contract.DashboardContract;
import dev.ledgerline.testsupport.token.TokenIssuer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Sends what the dashboard sends, and checks that the answers are what its contract promises (ADR-0046). */
@ReconciliationIntegrationTest
class DashboardContractIntegrationTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePayments payments;

    @Autowired
    private FakePsp psp;

    @Autowired
    private ReconciliationService reconciliation;

    @LocalServerPort
    private int port;

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();

    private final DashboardContract contract = DashboardContract.of("reconciliation");

    @Test
    void everythingTheDashboardAsksForIsAnsweredAsPromised() throws Exception {
        Company parked = company();
        parked.deliver(DAY, unannounced(1_000), unannounced(2_000));
        reconcile(parked, 1);
        String first = id(parked, "/v1/breaks?status=OPEN&reason=MISSING_IN_LEDGER&date=" + DAY, 2);
        String second = id(parked, "/v1/breaks?after=" + first, 1);
        id(parked, "/v1/breaks?date=" + DAY.plusDays(1), 0);
        id(parked, "/v1/breaks?reason=TIMING_DIFF", 0);
        id(parked, "/v1/breaks?status=RESOLVED", 0);
        call(parked, "GET", "/v1/breaks/" + first, null);
        resolve(parked, first, """
                {"action":"MOVE","note":"to its owner","destinations":[{"currency":"INR","accountId":"%s"}]}""".formatted(parked.bob));
        resolve(parked, second, """
                {"action":"MOVE","note":"too small to chase","destinations":[{"currency":"INR","writeOff":true}]}""");

        Company booked = company();
        booked.topUp(DAY.minusDays(1), booked.alice, 10_000);
        booked.deliver(
                DAY,
                booked.transfer(DAY, 1_000).withAmount(900),
                booked.transfer(DAY, 2_000).withAmount(1_900));
        reconcile(booked, 1);
        String wrong = id(booked, "/v1/breaks", 2);
        resolve(booked, wrong, """
                {"action":"CORRECT","note":"Alice pays what the PSP says","debitAccountId":"%s",
                 "creditAccountId":"%s","amount":100,"currency":"INR"}""".formatted(booked.bob, booked.alice));
        resolve(booked, id(booked, "/v1/breaks?status=OPEN", 1), """
                {"action":"ACCEPT","note":"the books are right"}""");

        Company late = company();
        Line topUp = late.topUp(DAY, late.alice, 1_000);
        for (int day = 0; day < 3; day++) {
            late.deliver(DAY.plusDays(day));
        }
        late.deliver(DAY.plusDays(3), topUp);
        reconcile(late, 4);
        resolve(late, id(late, "/v1/breaks?reason=MISSING_IN_PSP", 1), """
                {"action":"OFFSET","note":"the same payment","otherBreakId":"%s"}""".formatted(
                        id(late, "/v1/breaks?reason=MISSING_IN_LEDGER", 1)));

        contract.assertEverythingChecked();
    }

    /** A new one would reach the dashboard as a value it has never heard of. */
    @Test
    void theContractNamesEveryReasonAndStatus() {
        assertThat(DashboardContract.valuesOf("Reason")).containsExactlyInAnyOrder(names(Reason.values()));
        assertThat(DashboardContract.valuesOf("BreakStatus"))
                .containsExactlyInAnyOrder(names(SettlementBreak.State.values()));
    }

    private static String[] names(Enum<?>... values) {
        return Stream.of(values).map(Enum::name).toArray(String[]::new);
    }

    private Company company() {
        return new Company(ledger, payments, psp);
    }

    private void reconcile(Company company, int days) {
        for (int day = 0; day < days; day++) {
            assertThat(reconciliation.reconcile(company.tenant, DAY.plusDays(day)))
                    .isTrue();
        }
    }

    /** The id of the first break in a list, once the list has the expected length. */
    private String id(Company company, String path, int expected) throws Exception {
        JsonNode items = call(company, "GET", path, null).get("items");
        assertThat(items).as(path).hasSize(expected);
        return expected == 0 ? null : items.get(0).get("id").asString();
    }

    private void resolve(Company company, String breakId, String body) throws Exception {
        JsonNode answer = call(company, "PUT", "/v1/breaks/" + breakId + "/resolution", body);
        assertThat(answer.get("status").asString()).isEqualTo("RESOLVED");
    }

    /** With the token that Keycloak gives an operator at the dashboard. */
    private JsonNode call(Company company, String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .header("X-Tenant-Id", company.tenant.toString())
                .header(
                        "Authorization",
                        TokenIssuer.shared()
                                .token("reconciliation-service")
                                .name("asha")
                                .scopes("reconciliation:read", "reconciliation:resolve", "tenants:act")
                                .claim("azp", "ops-dashboard")
                                .claim("ledgerline_roles", List.of("dashboard-operator"))
                                .bearer())
                .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> answer = http.send(request, BodyHandlers.ofString());
        contract.check(method, path, body, answer.statusCode(), answer.body());
        return JsonMapper.shared().readTree(answer.body());
    }
}
