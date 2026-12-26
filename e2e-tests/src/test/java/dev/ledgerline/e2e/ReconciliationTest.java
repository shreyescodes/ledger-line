package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.e2e.SettlementDesk.Mismatch;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Stage 6 acceptance: every mistake that was planted in the settlement files is found, gets the
 * right reason and is in the report, and nothing else is.
 *
 * <p>The mistakes come from the PSP simulator, which knows them. The payments were made by the real
 * payment-service, and the money is counted in the real ledger.
 */
@RequiresDocker
class ReconciliationTest {

    private static final int PAYMENTS = 300;
    /** Ten of each reason. */
    private static final int MISTAKES = 60;

    private PaymentStack stack;

    @BeforeEach
    void start() throws Exception {
        SettlementDesk.awaitRoomBeforeMidnight();
        stack = new PaymentStack(getClass());
        // After this long, payment-service stops asking the PSP and leaves a payment to reconciliation.
        stack.payments.with("payment.saga.polling-budget", "PT2S");
        stack.start();
        stack.startReconciliation();
    }

    @AfterEach
    void close() {
        if (stack != null) {
            stack.close();
        }
    }

    @Test
    void everyPlantedMistakeIsFoundAndNothingElse() throws Exception {
        PaymentTenant tenant = new PaymentTenant(stack);
        SettlementDesk desk = new SettlementDesk(stack, tenant);
        LocalDate day = desk.day;
        desk.pay(PAYMENTS, tenant.fill(1_000_000));
        chargeBack(tenant);
        // The PSP executes the first one, and we never hear of it. The second one never reaches it.
        stack.pspBehaves("{\"fault\":\"ERROR_AFTER\",\"statusFault\":\"ERROR_BEFORE\",\"webhooks\":\"LOST\"}");
        UUID settled = inDoubt(tenant, 5_000);
        List<Mismatch> planted = desk.plant(MISTAKES);
        stack.pspBehaves("{\"fault\":\"ERROR_BEFORE\",\"statusFault\":\"ERROR_BEFORE\"}");
        UUID never = inDoubt(tenant, 7_000);
        desk.makeFile(day.plusDays(1), List.of());
        desk.makeFile(day.plusDays(2), List.of());

        // Day 1: what only one side has may still come.
        JsonNode first = desk.reconcile(day);
        assertThat(state(tenant, settled)).as("the file is the PSP's answer").isEqualTo("COMPLETED");
        assertThat(state(tenant, never)).isEqualTo("PSP_UNKNOWN");
        assertThat(counts(first))
                .isEqualTo(new TreeMap<>(Map.of(
                        "AMOUNT_MISMATCH",
                        10,
                        "CURRENCY_MISMATCH",
                        10,
                        "DUPLICATE_IN_PSP",
                        10,
                        "MISSING_IN_LEDGER",
                        10,
                        "MISSING_IN_PSP",
                        0,
                        "TIMING_DIFF",
                        20)));
        assertThat(first.at("/day/unresolvedPayments").asInt()).isEqualTo(1);

        // Day 2: the late lines come. Day 3: the others are given up, and so is the payment.
        JsonNode second = desk.reconcile(day.plusDays(1));
        JsonNode third = desk.reconcile(day.plusDays(2));
        report(first, second, third);

        List<JsonNode> breaks = desk.breaks();
        assertThat(breaks)
                .extracting(SettlementDesk::mismatch)
                .as("found, compared with planted")
                .containsExactlyInAnyOrderElementsOf(planted);
        assertThat(breaks)
                .allSatisfy(one -> assertThat(one.get("status").asString())
                        .isEqualTo(one.get("reason").asString().equals("TIMING_DIFF") ? "RESOLVED" : "OPEN"));
        assertThat(state(tenant, never)).as("in no file, so it never happened").isIn("FAILED", "COMPENSATED");
        assertThat(third.at("/day/unresolvedPayments").asInt()).isZero();

        // The money: all of it is explained, in the bank or in suspense.
        assertThat(desk.inLedger("PSP_CLEARING")).isEmpty();
        assertThat(desk.inLedger("SETTLEMENT_BANK")).isEqualTo(desk.paidOut(3));
        assertThat(desk.inLedger("SUSPENSE")).isNotEmpty().isEqualTo(SettlementDesk.parked(breaks));

        for (JsonNode one : breaks) {
            if (one.get("status").asString().equals("OPEN")) {
                desk.resolve(one);
            }
        }
        await().atMost(Duration.ofSeconds(20))
                .until(() -> desk.breaks().stream()
                        .allMatch(one -> one.get("status").asString().equals("RESOLVED")));
        assertThat(desk.inLedger("SUSPENSE")).isEmpty();
        assertThat(desk.postingsInLedger()).doesNotHaveDuplicates();
        desk.assertBooksAreSound();
    }

    private void chargeBack(PaymentTenant tenant) throws InterruptedException {
        UUID disputed = tenant.pay("PAYMENT", null, tenant.shop, 25_000);
        tenant.awaitCompleted(disputed);
        var _ = stack.psp().post("/control/chargebacks", "{\"paymentId\":\"%s\"}".formatted(disputed));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> stack.paymentDb()
                                .queryForObject("SELECT count(*) FROM chargeback WHERE state = 'POSTED'", Long.class)
                        == 1);
    }

    /** A payment whose outcome payment-service can't find out, and has stopped asking for. */
    private static UUID inDoubt(PaymentTenant tenant, long amount) throws InterruptedException {
        UUID payment = tenant.pay("TOP_UP", null, tenant.alice, amount);
        await().atMost(Duration.ofSeconds(20))
                .until(() -> tenant.api
                        .get("/v1/payments/" + payment)
                        .get("escalated")
                        .asBoolean());
        assertThat(state(tenant, payment)).isEqualTo("PSP_UNKNOWN");
        return payment;
    }

    private static String state(PaymentTenant tenant, UUID payment) throws InterruptedException {
        return tenant.api.get("/v1/payments/" + payment).get("status").asString();
    }

    private static Map<String, Integer> counts(JsonNode report) {
        return report.get("breaks")
                .propertyStream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey, one -> one.getValue().asInt(), Integer::sum, TreeMap::new));
    }

    private static void report(JsonNode... days) {
        for (JsonNode day : days) {
            System.out.printf(
                    "RECON %s: %d lines, %d matched, breaks found on this day by reason now %s, open %d,"
                            + " payments without outcome %d%n",
                    day.at("/day/date").asString(),
                    day.at("/day/lines").asInt(),
                    day.get("matched").asInt(),
                    counts(day),
                    day.get("openBreaks").asInt(),
                    day.at("/day/unresolvedPayments").asInt());
            for (JsonNode total : day.get("totals")) {
                System.out.printf("RECON   %s%n", total);
            }
        }
    }
}
