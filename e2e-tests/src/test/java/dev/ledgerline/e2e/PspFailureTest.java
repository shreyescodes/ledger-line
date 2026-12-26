package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ledgerline.testsupport.docker.RequiresDocker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.JsonNode;

/**
 * Stage 5 acceptance: every way the PSP can fail ends in a consistent ledger.
 *
 * <p>For each failure mode a new tenant sends payments of every type while the PSP misbehaves. Then
 * the PSP is repaired, every payment has to finish by itself, and {@link PaymentAudit} compares our
 * books with the PSP's.
 */
@RequiresDocker
class PspFailureTest {

    private static final int PAYMENTS = 24;
    private static final int CLIENTS = 12;
    private static final Set<String> FAILED = Set.of("FAILED", "COMPENSATED");

    // Steps in a payment's history: the new state and what led to it, as patterns for LIKE.
    private static final String IN_DOUBT = "PSP_UNKNOWN %";
    private static final String QUEUED = "PENDING_PSP %";
    private static final String CONFIRMED_AT_ONCE = "PSP_CONFIRMED confirmed by the PSP's answer";
    private static final String CONFIRMED_BY_WEBHOOK = "PSP_CONFIRMED confirmed by a webhook";
    private static final String CONFIRMED_BY_ASKING = "PSP_CONFIRMED confirmed by a status check";
    private static final String DECLINED_AT_ONCE = "% declined by the PSP's answer";
    private static final String DECLINED_BY_WEBHOOK = "% declined by a webhook";

    private static PaymentStack stack;

    enum Ending {
        ALL_COMPLETED,
        ALL_FAILED,
        /** Depends on what each payment met. */
        MIXED
    }

    /**
     * The ways to fail.
     *
     * <p>{@code evidence} is a step that some payments must have in their history. Without it a mode
     * that never took effect would pass. If the PSP executed a payment and its answer got lost, the
     * webhook says so, often before we have stopped trying. If that is lost too, only asking helps.
     */
    enum Mode {
        DECLINES("{'outcome':'DECLINE'}", Ending.ALL_FAILED, DECLINED_AT_ONCE),
        ANSWERS_LATER("{'outcome':'PROCESS_THEN_SUCCEED','processingMillis':300}", Ending.ALL_COMPLETED, IN_DOUBT),
        DECLINES_LATER("{'outcome':'PROCESS_THEN_DECLINE','processingMillis':300}", Ending.ALL_FAILED, IN_DOUBT),
        SLOW("{'latencyMillis':150}", Ending.ALL_COMPLETED, CONFIRMED_AT_ONCE),
        SLOWER_THAN_OUR_TIME_LIMIT("{'latencyMillis':900}", Ending.ALL_COMPLETED, IN_DOUBT),
        TIMES_OUT_BEFORE_EXECUTING("{'fault':'TIMEOUT_BEFORE'}", Ending.MIXED, IN_DOUBT),
        TIMES_OUT_AFTER_EXECUTING("{'fault':'TIMEOUT_AFTER'}", Ending.ALL_COMPLETED, CONFIRMED_BY_WEBHOOK),
        TIMES_OUT_AND_LOSES_WEBHOOKS(
                "{'fault':'TIMEOUT_AFTER','webhooks':'LOST'}", Ending.ALL_COMPLETED, CONFIRMED_BY_ASKING),
        FAILS_BEFORE_EXECUTING("{'fault':'ERROR_BEFORE'}", Ending.MIXED, IN_DOUBT),
        FAILS_AFTER_EXECUTING("{'fault':'ERROR_AFTER'}", Ending.ALL_COMPLETED, CONFIRMED_BY_WEBHOOK),
        FAILS_AND_LOSES_WEBHOOKS(
                "{'fault':'ERROR_AFTER','webhooks':'LOST'}", Ending.ALL_COMPLETED, CONFIRMED_BY_ASKING),
        BREAKS_THE_CONNECTION("{'fault':'DROP_AFTER'}", Ending.ALL_COMPLETED, CONFIRMED_BY_WEBHOOK),
        BREAKS_THE_CONNECTION_AND_LOSES_WEBHOOKS(
                "{'fault':'DROP_AFTER','webhooks':'LOST'}", Ending.ALL_COMPLETED, CONFIRMED_BY_ASKING),
        FAILS_AFTER_DECLINING("{'outcome':'DECLINE','fault':'ERROR_AFTER'}", Ending.MIXED, DECLINED_BY_WEBHOOK),
        PARTIAL_OUTAGE(
                "{'fault':'TIMEOUT_AFTER','faultPercent':50,'webhooks':'LOST'}",
                Ending.ALL_COMPLETED,
                CONFIRMED_AT_ONCE),
        STATUS_CHECKS_FAIL_TOO(
                "{'fault':'ERROR_AFTER','statusFault':'ERROR_BEFORE','webhooks':'LOST'}",
                Ending.ALL_COMPLETED,
                CONFIRMED_BY_ASKING),
        LOSES_WEBHOOKS(
                "{'outcome':'PROCESS_THEN_SUCCEED','processingMillis':300,'webhooks':'LOST'}",
                Ending.ALL_COMPLETED,
                CONFIRMED_BY_ASKING),
        REPEATS_WEBHOOKS(
                "{'outcome':'PROCESS_THEN_SUCCEED','processingMillis':300,'webhooks':'DUPLICATED'}",
                Ending.ALL_COMPLETED,
                CONFIRMED_BY_WEBHOOK),
        MIXES_UP_WEBHOOKS(
                "{'outcome':'PROCESS_THEN_SUCCEED','processingMillis':300,'webhooks':'OUT_OF_ORDER'}",
                Ending.ALL_COMPLETED,
                CONFIRMED_BY_WEBHOOK);

        private final String behaviour;
        private final Ending ending;
        private final String evidence;

        Mode(String behaviour, Ending ending, String evidence) {
            this.behaviour = behaviour.replace('\'', '"');
            this.ending = ending;
            this.evidence = evidence;
        }
    }

    @BeforeAll
    static void start() throws Exception {
        stack = new PaymentStack(PspFailureTest.class);
        stack.start();
    }

    @AfterAll
    static void stop() {
        if (stack != null) {
            stack.close();
        }
    }

    @BeforeEach
    void repair() throws InterruptedException {
        stack.pspBehaves("{}");
    }

    @ParameterizedTest
    @EnumSource
    void endsInAConsistentLedger(Mode mode) throws Exception {
        PaymentTenant tenant = new PaymentTenant(stack);
        UUID refundable = tenant.fill(1_000_000);

        stack.pspBehaves(mode.behaviour);
        List<UUID> payments = pay(tenant, refundable);
        stack.pspBehaves("{}");
        tenant.awaitAllFinished();

        PaymentAudit audit = new PaymentAudit(stack, tenant);
        audit.check();
        assertThat(audit.incidents()).isEmpty();
        report(mode.name(), tenant, payments);
        assertEnding(mode, tenant, payments);
    }

    /** The first result counts. The contradiction is reported and nothing is booked. */
    @Test
    void aContradictingWebhookChangesNothingAndIsReported() throws Exception {
        PaymentTenant tenant = new PaymentTenant(stack);
        UUID refundable = tenant.fill(1_000_000);

        stack.pspBehaves("{\"webhooks\":\"CONTRADICTORY\"}");
        List<UUID> payments = pay(tenant, refundable);
        PaymentAudit audit = new PaymentAudit(stack, tenant);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(audit.incidents().getOrDefault("CONTRADICTING_OUTCOME", List.of()))
                        .containsExactlyInAnyOrderElementsOf(payments));
        tenant.awaitAllFinished();

        audit.check();
        assertThat(states(tenant, payments)).containsOnlyKeys("COMPLETED");
        report("CONTRADICTORY_WEBHOOKS", tenant, payments);
    }

    /** Payments are accepted and wait. None can have been executed, so none may be in doubt. */
    @Test
    void paymentsWaitWhileThePspIsDown() throws Exception {
        PaymentTenant tenant = new PaymentTenant(stack);
        UUID refundable = tenant.fill(1_000_000);

        stack.stopPsp();
        List<UUID> payments = pay(tenant, refundable);
        assertThat(states(tenant, payments)).containsOnlyKeys("PENDING_PSP");
        stack.psp.start();
        tenant.awaitAllFinished();

        PaymentAudit audit = new PaymentAudit(stack, tenant);
        audit.check();
        assertThat(audit.incidents()).isEmpty();
        assertThat(states(tenant, payments)).containsOnlyKeys("COMPLETED");
        assertThat(with(IN_DOUBT, tenant, payments)).isZero();
        report("PSP_IS_DOWN", tenant, payments);
    }

    /** Refunds and chargebacks take money back the way it came, and a repeated chargeback counts once. */
    @Test
    void refundsAndChargebacksReachTheLedgerOnce() throws Exception {
        PaymentTenant tenant = new PaymentTenant(stack);
        tenant.fill(1_000_000);
        UUID refunded = tenant.pay("PAYMENT", tenant.alice, tenant.shop, 40_000);
        UUID disputed = tenant.pay("PAYMENT", null, tenant.shop, 25_000);
        tenant.awaitCompleted(refunded);
        tenant.awaitCompleted(disputed);

        tenant.awaitCompleted(tenant.refund(refunded, 15_000));
        tenant.awaitCompleted(tenant.refund(refunded, 25_000));
        stack.pspBehaves("{\"webhooks\":\"DUPLICATED\"}");
        JsonNode chargeback = stack.psp().post("/control/chargebacks", "{\"paymentId\":\"%s\"}".formatted(disputed));

        await().atMost(Duration.ofSeconds(20))
                .until(() -> stack.paymentDb()
                                .queryForObject("SELECT count(*) FROM chargeback WHERE state = 'POSTED'", Long.class)
                        == 1);
        PaymentAudit audit = new PaymentAudit(stack, tenant)
                .withChargeback(
                        UUID.fromString(chargeback.get("id").asString()),
                        new PaymentAudit.Chargeback(
                                disputed,
                                chargeback.get("amount").asLong(),
                                chargeback.get("fee").asLong()));
        audit.check();
        assertThat(audit.incidents()).isEmpty();
        assertThat(tenant.api
                        .get("/v1/payments/" + disputed)
                        .get("chargedBackAmount")
                        .asLong())
                .isEqualTo(25_000);
    }

    private static List<UUID> pay(PaymentTenant tenant, UUID refundable) throws Exception {
        List<Future<UUID>> sent = new ArrayList<>();
        try (ExecutorService clients = Executors.newFixedThreadPool(CLIENTS)) {
            for (int i = 0; i < PAYMENTS; i++) {
                int number = i;
                sent.add(clients.submit(() -> tenant.payment(number, refundable)));
            }
            List<UUID> payments = new ArrayList<>();
            for (Future<UUID> one : sent) {
                payments.add(one.get(1, TimeUnit.MINUTES));
            }
            return payments;
        }
    }

    private static void assertEnding(Mode mode, PaymentTenant tenant, List<UUID> payments) {
        Map<String, Long> states = states(tenant, payments);
        switch (mode.ending) {
            case ALL_COMPLETED -> assertThat(states).containsOnlyKeys("COMPLETED");
            case ALL_FAILED -> assertThat(FAILED).containsAll(states.keySet());
            case MIXED -> assertThat(states.keySet()).containsAnyElementsOf(FAILED);
        }
        assertThat(with(mode.evidence, tenant, payments))
                .as("payments with a step like '%s'", mode.evidence)
                .isPositive();
    }

    private static void report(String mode, PaymentTenant tenant, List<UUID> payments) {
        System.out.printf(
                "PSP %-40s %s; in doubt %d, queued %d; confirmed at once %d, by webhook %d, by asking %d%n",
                mode,
                states(tenant, payments),
                with(IN_DOUBT, tenant, payments),
                with(QUEUED, tenant, payments),
                with(CONFIRMED_AT_ONCE, tenant, payments),
                with(CONFIRMED_BY_WEBHOOK, tenant, payments),
                with(CONFIRMED_BY_ASKING, tenant, payments));
    }

    private static Map<String, Long> states(PaymentTenant tenant, List<UUID> payments) {
        return stack
                .paymentDb()
                .query(
                        "SELECT id, state FROM payment WHERE tenant_id = ?",
                        (row, _) -> new Seen(row.getObject(1, UUID.class), row.getString(2)),
                        tenant.id)
                .stream()
                .filter(seen -> payments.contains(seen.payment()))
                .collect(Collectors.groupingBy(Seen::state, TreeMap::new, Collectors.counting()));
    }

    /** How many of the payments have such a step in their history. */
    private static long with(String step, PaymentTenant tenant, List<UUID> payments) {
        return stack
                .paymentDb()
                .queryForList(
                        "SELECT DISTINCT t.payment_id FROM payment_transition t JOIN payment p ON p.id = t.payment_id"
                                + " WHERE p.tenant_id = ? AND t.to_state || ' ' || t.cause LIKE ?",
                        UUID.class,
                        tenant.id,
                        step)
                .stream()
                .filter(payments::contains)
                .count();
    }

    private record Seen(UUID payment, String state) {}
}
