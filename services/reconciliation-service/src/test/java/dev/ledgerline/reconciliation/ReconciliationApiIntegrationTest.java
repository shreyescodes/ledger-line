package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.Company.unannounced;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.reconciliation.Company.Line;
import dev.ledgerline.reconciliation.Ops.Answer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** Asking for a day, its report, and finding breaks. */
@ReconciliationIntegrationTest
class ReconciliationApiIntegrationTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePayments payments;

    @Autowired
    private FakePsp psp;

    @LocalServerPort
    private int port;

    private Company acme;
    private Ops asha;

    @BeforeEach
    void open() {
        acme = new Company(ledger, payments, psp);
        asha = new Ops(port, acme.tenant, "asha");
    }

    @Test
    void reconcilesADayInTheBackgroundAndReportsIt() {
        Line good = acme.topUp(DAY, acme.alice, 5_000);
        Line wrong = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, good, wrong.withAmount(1_100), good);

        assertThat(asha.put("/v1/reconciliations/" + DAY).status()).isEqualTo(202);
        JsonNode report = finished(DAY);

        assertThat(report.at("/day/lines").asInt()).isEqualTo(3);
        assertThat(report.at("/day/unresolvedPayments").asInt()).isZero();
        assertThat(report.get("matched").asInt()).isEqualTo(1);
        assertThat(report.get("openBreaks").asInt()).isEqualTo(2);
        assertThat(report.get("breaks").toString())
                .isEqualTo(
                        "{\"AMOUNT_MISMATCH\":1,\"CURRENCY_MISMATCH\":0,\"MISSING_IN_PSP\":0,\"MISSING_IN_LEDGER\":0,"
                                + "\"TIMING_DIFF\":0,\"DUPLICATE_IN_PSP\":1}");
        JsonNode total = report.at("/totals/0");
        assertThat(total.get("currency").asString()).isEqualTo("INR");
        assertThat(total.get("opening").asLong()
                        + total.get("booked").asLong()
                        - total.get("settled").asLong()
                        - total.get("parked").asLong())
                .isEqualTo(total.get("closing").asLong())
                .isZero();
        assertThat(total.get("booked").asLong()).isEqualTo(6_000);
        assertThat(total.get("settled").asLong()).isEqualTo(11_100);
        assertThat(ledger.transactions(acme.tenant))
                .anySatisfy(posted -> assertThat(posted.id())
                        .hasToString(total.get("settlementTransactionId").asString()));

        Answer again = asha.put("/v1/reconciliations/" + DAY);
        assertThat(again.status()).as("done already").isEqualTo(200);
        assertThat(again.body().get("status").asString()).isEqualTo("COMPLETED");
        assertThat(asha.get("/v1/reconciliations").body().get("items").size()).isEqualTo(1);
    }

    @Test
    void saysWhyADayFailed() {
        assertThat(asha.put("/v1/reconciliations/" + DAY).status()).isEqualTo(202);

        await().untilAsserted(() -> {
            JsonNode day = asha.get("/v1/reconciliations/" + DAY).body().get("day");
            assertThat(day.get("status").asString()).isEqualTo("FAILED");
            assertThat(day.get("failure").asString()).contains("no settlement file for 2026-11-02 yet");
        });
    }

    @ParameterizedTest
    @CsvSource({
        "GET, /v1/reconciliations/2026-11-02, 404, unknown-day",
        "PUT, /v1/reconciliations/2026-11-10, 422, day-not-over",
        "PUT, /v1/reconciliations/2026-11-05, 409, day-out-of-order",
        "GET, /v1/breaks/00000000-0000-0000-0000-000000000000, 404, unknown-break"
    })
    void refusalsAreProblems(String method, String path, int status, String problem) {
        if (problem.equals("day-out-of-order")) {
            acme.deliver(DAY);
            assertThat(asha.put("/v1/reconciliations/" + DAY).status()).isEqualTo(202);
            var _ = finished(DAY);
        }

        Answer answer = method.equals("GET") ? asha.get(path) : asha.put(path);

        assertThat(answer.status()).isEqualTo(status);
        assertThat(answer.problem()).isEqualTo(problem);
    }

    @ParameterizedTest
    @CsvSource({
        "/v1/reconciliations/yesterday",
        "/v1/reconciliations/2026-02-30",
        "/v1/breaks/1",
        "/v1/breaks?status=GONE",
        "/v1/breaks?reason=BAD_LUCK",
        "/v1/breaks?date=yesterday"
    })
    void nonsenseIsABadRequest(String path) {
        assertThat(asha.get(path).status()).isEqualTo(400);
    }

    @Test
    void findsBreaksPageByPage() {
        Line wrong = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, unannounced(1), wrong.withAmount(5), unannounced(2), unannounced(3), unannounced(4));
        assertThat(asha.put("/v1/reconciliations/" + DAY).status()).isEqualTo(202);
        var _ = finished(DAY);

        List<UUID> seen = new ArrayList<>();
        String after = "";
        int pages = 0;
        while (after != null) {
            JsonNode page = asha.get("/v1/breaks?limit=2" + after).body();
            page.get("items")
                    .forEach(item -> seen.add(UUID.fromString(item.get("id").asString())));
            JsonNode next = page.get("nextCursor");
            after = next == null || next.isNull() ? null : "&after=" + next.asString();
            pages++;
        }

        assertThat(seen).hasSize(5).doesNotHaveDuplicates();
        assertThat(pages).isEqualTo(3);
        assertThat(count("?reason=AMOUNT_MISMATCH")).isEqualTo(1);
        assertThat(count("?reason=MISSING_IN_LEDGER&status=OPEN&date=" + DAY)).isEqualTo(4);
        assertThat(count("?status=RESOLVED")).isZero();
        assertThat(count("?date=" + DAY.plusDays(1))).isZero();

        JsonNode found = asha.get("/v1/breaks?reason=AMOUNT_MISMATCH").body().at("/items/0");
        assertThat(found.at("/line/amount").asLong()).isEqualTo(5);
        assertThat(found.at("/line/paymentId").asString())
                .isEqualTo(wrong.paymentId().toString());
        assertThat(found.at("/transaction/amount").asLong()).isEqualTo(1_000);
        assertThat(found.at("/parked/0/amount").asLong()).isEqualTo(995);
    }

    private int count(String filter) {
        return asha.get("/v1/breaks" + filter).body().get("items").size();
    }

    private JsonNode finished(LocalDate day) {
        return await().until(
                        () -> asha.get("/v1/reconciliations/" + day).body(),
                        report -> report.at("/day/status").asString("").equals("COMPLETED"));
    }
}
