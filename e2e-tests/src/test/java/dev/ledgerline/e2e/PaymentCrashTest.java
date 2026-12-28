package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.testsupport.docker.RequiresDocker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Stage 5 acceptance: killing payment-service in the middle of its sagas loses no payment and
 * executes none twice.
 *
 * <p>Clients send payments without a pause, while the PSP loses answers and the test kills
 * payment-service with SIGKILL, again and again, and once the ledger. Clients repeat a request with
 * the same key until they get an answer. In the end each request must have led to one payment, and
 * our books must match the PSP's.
 */
@RequiresDocker
class PaymentCrashTest {

    private static final int CLIENTS = 16;
    /**
     * How the PSP behaves before each kill. Always slow enough that a kill finds payments there.
     * Without webhooks only the restarted service itself can find out what became of them.
     */
    private static final List<String> ROUNDS = List.of("""
            {"latencyMillis":60,"fault":"TIMEOUT_AFTER","faultPercent":20,"webhooks":"LOST"}""", """
            {"latencyMillis":60,"fault":"ERROR_BEFORE","faultPercent":20}""", """
            {"latencyMillis":60,"outcome":"DECLINE","webhooks":"LOST"}""", """
            {"latencyMillis":60,"outcome":"PROCESS_THEN_SUCCEED","processingMillis":200,"webhooks":"DUPLICATED"}""");

    private final Answers answers = new Answers(CLIENTS);
    private PaymentStack stack;
    private volatile boolean stop;

    @BeforeEach
    void start() throws Exception {
        stack = new PaymentStack(getClass());
        stack.start();
    }

    @AfterEach
    void close() {
        if (stack != null) {
            stack.close();
        }
    }

    @Test
    void killingTheServiceMidSagaLosesAndRepeatsNothing() throws Exception {
        PaymentTenant tenant = new PaymentTenant(stack);
        UUID refundable = tenant.fill(100_000_000);

        List<Map<String, Long>> openAtKill = new ArrayList<>();
        List<UUID> payments = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(CLIENTS)) {
            List<Future<List<UUID>>> clients = new ArrayList<>();
            for (int i = 0; i < CLIENTS; i++) {
                int client = i;
                clients.add(pool.submit(() -> payWithoutPause(tenant, refundable, client)));
            }
            try {
                for (int round = 0; round < ROUNDS.size(); round++) {
                    stack.pspBehaves(ROUNDS.get(round));
                    int[] before = answers.soFar();
                    Thread.sleep(1_500); // let some load through between kills
                    answers.awaitOneMoreForEveryone(before, clients);
                    stack.payments.kill();
                    openAtKill.add(openByState(tenant));
                    stack.payments.launch();
                    if (round == 1) {
                        stack.ledger.kill();
                        stack.ledger.launch();
                        stack.ledger.awaitReady();
                    }
                    stack.payments.awaitReady();
                }
                Thread.sleep(1_500);
            } finally {
                stop = true;
            }
            for (Future<List<UUID>> client : clients) {
                payments.addAll(client.get(2, TimeUnit.MINUTES));
            }
        }
        stack.pspBehaves("{}");
        tenant.awaitAllFinished();
        report(tenant, payments, openAtKill);

        assertThat(new HashSet<>(payments)).as("one payment per request").hasSameSizeAs(payments);
        assertThat(count(tenant, "SELECT count(*) FROM payment WHERE tenant_id = ?"))
                .as("payments, with the three that filled the accounts")
                .isEqualTo(payments.size() + 3L);
        PaymentAudit audit = new PaymentAudit(stack, tenant);
        audit.check();
        assertThat(audit.incidents()).isEmpty();
        assertThat(lostInACrash(tenant))
                .as("a kill hit while the PSP had a payment, or else this run proved nothing")
                .isPositive();
    }

    private List<UUID> payWithoutPause(PaymentTenant tenant, UUID refundable, int client) throws InterruptedException {
        List<UUID> sent = new ArrayList<>();
        for (int i = client; !stop; i++) {
            sent.add(tenant.payment(i, refundable));
            answers.add(client);
        }
        return sent;
    }

    private void report(PaymentTenant tenant, List<UUID> payments, List<Map<String, Long>> openAtKill) {
        System.out.printf(
                "SAGA %d payments, payment-service killed %d times and the ledger once, %d client retries%n",
                payments.size(), ROUNDS.size(), tenant.api.retries.get());
        openAtKill.forEach(open -> System.out.printf("SAGA open at a kill: %s%n", open));
        System.out.printf(
                "SAGA %d payments were at the PSP when their process died; ended as %s%n",
                lostInACrash(tenant),
                byState(tenant, "SELECT state, count(*) FROM payment WHERE tenant_id = ? GROUP BY 1"));
    }

    private long lostInACrash(PaymentTenant tenant) {
        return count(
                tenant,
                "SELECT count(*) FROM payment_transition t JOIN payment p ON p.id = t.payment_id"
                        + " WHERE p.tenant_id = ? AND t.cause LIKE '%lost in a crash%'");
    }

    private Map<String, Long> openByState(PaymentTenant tenant) {
        return byState(
                tenant,
                "SELECT state, count(*) FROM payment WHERE tenant_id = ?"
                        + " AND state NOT IN ('COMPLETED', 'COMPENSATED', 'FAILED') GROUP BY 1");
    }

    private Map<String, Long> byState(PaymentTenant tenant, String sql) {
        Map<String, Long> states = new TreeMap<>();
        stack.paymentDb()
                .query(
                        sql,
                        row -> {
                            states.put(row.getString(1), row.getLong(2));
                        },
                        tenant.id);
        return states;
    }

    private long count(PaymentTenant tenant, String sql) {
        return stack.paymentDb().queryForObject(sql, Long.class, tenant.id);
    }
}
