package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.e2e.PaymentStack.PspRecord;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import tools.jackson.databind.JsonNode;

/**
 * Plants mistakes in the settlement files of one tenant, has them reconciled, and compares what
 * came out with what was planted and with what the PSP paid.
 */
final class SettlementDesk {

    /** In this order, so that each kind gets as many as the others. */
    private static final List<String> REASONS = List.of(
            "AMOUNT_MISMATCH",
            "CURRENCY_MISMATCH",
            "MISSING_IN_PSP",
            "MISSING_IN_LEDGER",
            "TIMING_DIFF",
            "DUPLICATE_IN_PSP");

    final ApiClient api;
    final LocalDate day;

    private final PaymentStack stack;
    private final PaymentTenant tenant;

    /**
     * What to expect, or what was found.
     *
     * @param about the payment, or the PSP's reference if there is none
     */
    record Mismatch(String reason, String about) {}

    SettlementDesk(PaymentStack stack, PaymentTenant tenant) {
        this.stack = stack;
        this.tenant = tenant;
        this.api = new ApiClient(stack.reconciliation, stack.http, tenant.id, "asha");
        this.day = LocalDate.now(ZoneOffset.UTC);
    }

    /**
     * All payments of a test have to be on one UTC day, and that is the first settlement day. Waits for
     * the new day if this one is nearly over.
     */
    static void awaitRoomBeforeMidnight() throws InterruptedException {
        Instant now = Instant.now();
        Instant midnight = LocalDate.ofInstant(now, ZoneOffset.UTC)
                .plusDays(1)
                .atTime(LocalTime.MIDNIGHT)
                .toInstant(ZoneOffset.UTC);
        Duration left = Duration.between(now, midnight);
        if (left.compareTo(Duration.ofMinutes(3)) < 0) {
            Thread.sleep(left.plusSeconds(1));
        }
    }

    /** Sends payments of every kind and waits until they are done. */
    void pay(int payments, UUID refundable) throws Exception {
        try (ExecutorService clients = Executors.newFixedThreadPool(16)) {
            List<Future<UUID>> sent = new ArrayList<>();
            for (int i = 0; i < payments; i++) {
                int number = i;
                sent.add(clients.submit(() -> tenant.payment(number, refundable)));
            }
            for (Future<UUID> one : sent) {
                var _ = one.get(1, TimeUnit.MINUTES);
            }
        }
        tenant.awaitAllFinished();
    }

    /** Makes the first day's file with mistakes, each in a line of its own. */
    List<Mismatch> plant(int mistakes) throws InterruptedException {
        List<PspRecord> settled = new ArrayList<>(stack.pspRecords().stream()
                .filter(payment -> payment.status().equals("SUCCEEDED"))
                .toList());
        // The types take turns and so do the reasons, so without this each reason would get only one type.
        Collections.shuffle(settled, new Random(6));
        assertThat(settled).hasSizeGreaterThan(mistakes);
        List<String> wanted = new ArrayList<>();
        for (int i = 0; i < mistakes; i++) {
            PspRecord payment = settled.get(i);
            String reason = REASONS.get(i % REASONS.size());
            wanted.add(
                    reason.equals("MISSING_IN_LEDGER")
                            ? "{\"reason\":\"%s\",\"amount\":%d}".formatted(reason, 1_000 + i)
                            : "{\"reason\":\"%s\",\"paymentId\":\"%s\"}".formatted(reason, payment.payment()));
        }
        List<Mismatch> planted = new ArrayList<>();
        for (JsonNode one : makeFile(day, wanted).get("planted")) {
            JsonNode payment = one.get("paymentId");
            planted.add(new Mismatch(
                    one.get("reason").asString(),
                    (payment == null || payment.isNull() ? one.get("pspRef") : payment).asString()));
        }
        assertThat(planted).hasSize(mistakes);
        return planted;
    }

    JsonNode makeFile(LocalDate date, List<String> mistakes) throws InterruptedException {
        return stack.psp().post("/control/settlements", """
                {"account":"%s","date":"%s","discrepancies":[%s]}""".formatted(tenant.id, date, String.join(",", mistakes)));
    }

    /** Asks for a day until it is done. Asking again after a crash is what makes it go on. */
    JsonNode reconcile(LocalDate date) throws InterruptedException {
        await().atMost(Duration.ofSeconds(60))
                .pollInterval(Duration.ofMillis(200))
                .until(() -> isDone(api.put("/v1/reconciliations/" + date, "")));
        return api.get("/v1/reconciliations/" + date);
    }

    private static boolean isDone(JsonNode answer) {
        return answer.path("status").asString("").equals("COMPLETED");
    }

    List<JsonNode> breaks() throws InterruptedException {
        List<JsonNode> all = new ArrayList<>();
        String after = "";
        while (after != null) {
            JsonNode page = api.get("/v1/breaks?limit=200" + after);
            page.get("items").forEach(all::add);
            JsonNode next = page.path("nextCursor");
            after = next.isMissingNode() || next.isNull() ? null : "&after=" + next.asString();
        }
        return all;
    }

    /** A break in the terms of what was planted. */
    static Mismatch mismatch(JsonNode found) {
        for (String about : List.of("/line/paymentId", "/transaction/reference", "/line/pspRef")) {
            JsonNode value = found.at(about);
            if (!value.isMissingNode() && !value.isNull()) {
                return new Mismatch(found.get("reason").asString(), value.asString());
            }
        }
        throw new IllegalStateException("about nothing: " + found);
    }

    /** Writes off what is parked, and accepts the rest. Real people would look first. */
    void resolve(JsonNode found) throws InterruptedException {
        List<String> destinations = new ArrayList<>();
        found.get("parked")
                .forEach(amount -> destinations.add("{\"currency\":\"%s\",\"writeOff\":true}"
                        .formatted(amount.get("currency").asString())));
        String resolution = destinations.isEmpty()
                ? "{\"action\":\"ACCEPT\",\"note\":\"end-to-end test\"}"
                : "{\"action\":\"MOVE\",\"note\":\"end-to-end test\",\"destinations\":[%s]}"
                        .formatted(String.join(",", destinations));
        var _ = api.put("/v1/breaks/" + found.get("id").asString() + "/resolution", resolution);
    }

    /** What the PSP paid into the bank for all files, per currency, worked out from the files themselves. */
    Map<String, Long> paidOut(int days) throws IOException, InterruptedException {
        Map<String, Long> net = new HashMap<>();
        for (int i = 0; i < days; i++) {
            HttpRequest request = HttpRequest.newBuilder(
                            stack.psp.url("/psp/settlements/" + day.plusDays(i) + "/" + tenant.id))
                    .build();
            String csv = stack.http
                    .send(request, HttpResponse.BodyHandlers.ofString())
                    .body();
            csv.lines().skip(1).filter(line -> !line.startsWith("#END")).forEach(line -> {
                String[] columns = line.split(",", -1);
                long amount = Long.parseLong(columns[4]);
                switch (columns[3]) {
                    case "PAY_IN" -> net.merge(columns[5], amount, Long::sum);
                    case "PAY_OUT", "CHARGEBACK", "DISPUTE_FEE" -> net.merge(columns[5], -amount, Long::sum);
                    default -> assertThat(columns[3]).isEqualTo("ON_US");
                }
            });
        }
        net.values().removeIf(amount -> amount == 0);
        return net;
    }

    /** One of the tenant's own accounts, debits minus credits, per currency. Zeros are left out. */
    Map<String, Long> inLedger(String accountType) {
        Map<String, Long> balances = new HashMap<>();
        stack.ledgerDb()
                .query(
                        """
                        SELECT e.currency, sum(CASE e.side WHEN 'DEBIT' THEN e.amount ELSE -e.amount END)
                        FROM entry e JOIN account a ON a.id = e.account_id
                        WHERE a.tenant_id = ? AND a.type = ? GROUP BY 1
                        """,
                        row -> {
                            balances.put(row.getString(1), row.getLong(2));
                        },
                        tenant.id,
                        accountType);
        balances.values().removeIf(balance -> balance == 0);
        return balances;
    }

    /** What the open breaks say is in SUSPENSE, per currency, without zeros. */
    static Map<String, Long> parked(List<JsonNode> breaks) {
        Map<String, Long> parked = new HashMap<>();
        breaks.stream()
                .filter(one -> !one.get("status").asString().equals("RESOLVED"))
                .forEach(one -> one.get("parked")
                        .forEach(amount -> parked.merge(
                                amount.get("currency").asString(),
                                amount.get("amount").asLong(),
                                Long::sum)));
        parked.values().removeIf(amount -> amount == 0);
        return parked;
    }

    /** Everything that this service posted, by reference. Each one may be there only once. */
    List<String> postingsInLedger() {
        return stack.ledgerDb()
                .queryForList(
                        "SELECT reference FROM ledger_transaction WHERE tenant_id = ?"
                                + " AND type IN ('SETTLEMENT', 'ADJUSTMENT') ORDER BY reference",
                        String.class,
                        tenant.id);
    }

    void assertBooksAreSound() throws InterruptedException {
        JsonNode invariants = new ApiClient(stack.ledger, stack.http, tenant.id).get("/v1/invariants");
        assertThat(invariants.get("ok").asBoolean()).as("%s", invariants).isTrue();
    }
}
