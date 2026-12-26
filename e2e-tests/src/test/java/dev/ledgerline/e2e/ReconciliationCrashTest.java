package dev.ledgerline.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.e2e.SettlementDesk.Mismatch;
import dev.ledgerline.testsupport.docker.RequiresDocker;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Killing reconciliation-service with SIGKILL, in every phase of a day and while people resolve
 * breaks, loses nothing and posts nothing twice.
 */
@RequiresDocker
class ReconciliationCrashTest {

    private static final int PAYMENTS = 600;
    private static final int MISTAKES = 240;

    /** Where to kill: as soon as a query on one of the databases counts this much. */
    private enum Moment {
        IMPORTING("SELECT count(*) FROM settlement_line WHERE tenant_id = ?", 100),
        LOADING_THE_BOOKS("SELECT count(*) FROM book_item WHERE tenant_id = ?", 100),
        MATCHING("SELECT count(*) FROM settlement_break WHERE tenant_id = ?", 40),
        POSTING(null, 20),
        POSTING_MORE(null, 60),
        POSTING_THE_REST(null, 105);

        private final String sql;
        private final int count;

        /** Without a query, it is about our postings in the ledger. */
        Moment(String sql, int count) {
            this.sql = sql;
            this.count = count;
        }
    }

    private PaymentStack stack;

    @BeforeEach
    void start() throws Exception {
        SettlementDesk.awaitRoomBeforeMidnight();
        stack = new PaymentStack(getClass());
        // Small chunks, so that every phase has many places to stop at.
        stack.reconciliation.with("reconciliation.chunk-size", 10);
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
    void killingItAnywhereLosesAndRepeatsNothing() throws Exception {
        PaymentTenant tenant = new PaymentTenant(stack);
        SettlementDesk desk = new SettlementDesk(stack, tenant);
        desk.pay(PAYMENTS, tenant.fill(1_000_000));
        List<Mismatch> planted = desk.plant(MISTAKES);
        desk.makeFile(desk.day.plusDays(1), List.of());
        desk.makeFile(desk.day.plusDays(2), List.of());

        long unsaved = 0;
        for (Moment moment : Moment.values()) {
            var _ = desk.api.put("/v1/reconciliations/" + desk.day, "");
            awaitMoment(moment, tenant);
            stack.reconciliation.kill();
            unsaved += reportKill(moment, tenant);
            stack.startReconciliation();
        }
        for (int i = 0; i < 3; i++) {
            var _ = desk.reconcile(desk.day.plusDays(i));
        }

        List<JsonNode> breaks = desk.breaks();
        assertThat(breaks)
                .extracting(SettlementDesk::mismatch)
                .as("found, compared with planted")
                .containsExactlyInAnyOrderElementsOf(planted);
        assertThat(desk.postingsInLedger()).doesNotHaveDuplicates();
        assertThat(desk.inLedger("PSP_CLEARING")).isEmpty();
        assertThat(desk.inLedger("SETTLEMENT_BANK")).isEqualTo(desk.paidOut(3));
        assertThat(desk.inLedger("SUSPENSE")).isEqualTo(SettlementDesk.parked(breaks));
        assertThat(unsaved)
                .as("a kill hit between a posting and saving it, or else this run proved nothing")
                .isPositive();

        resolveAllWhileItIsKilled(desk, breaks);

        assertThat(desk.breaks())
                .allSatisfy(one -> assertThat(one.get("status").asString()).isEqualTo("RESOLVED"));
        assertThat(desk.postingsInLedger()).doesNotHaveDuplicates();
        assertThat(desk.inLedger("SUSPENSE")).isEmpty();
        desk.assertBooksAreSound();
    }

    /** People send the same decision again until they get an answer, like every well-behaved client. */
    private void resolveAllWhileItIsKilled(SettlementDesk desk, List<JsonNode> breaks) throws Exception {
        List<JsonNode> open = breaks.stream()
                .filter(one -> one.get("status").asString().equals("OPEN"))
                .toList();
        int before = desk.postingsInLedger().size();
        try (ExecutorService people = Executors.newFixedThreadPool(4)) {
            List<Future<?>> decisions = new ArrayList<>();
            for (JsonNode one : open) {
                decisions.add(people.submit(() -> {
                    desk.resolve(one);
                    return null;
                }));
            }
            for (int share = 1; share <= 2; share++) {
                int enough = before + share * open.size() / 4;
                await(() -> desk.postingsInLedger().size() >= enough);
                stack.reconciliation.kill();
                System.out.printf(
                        "RECON killed while resolving: %s%n",
                        stack.reconciliationDb()
                                .queryForList("SELECT state, count(*) FROM settlement_break GROUP BY 1 ORDER BY 1"));
                stack.startReconciliation();
            }
            for (Future<?> decision : decisions) {
                var _ = decision.get(2, TimeUnit.MINUTES);
            }
        }
        // Whoever got a 202 doesn't ask again. The service finishes those by itself.
        await(() -> stack.reconciliationDb()
                        .queryForObject("SELECT count(*) FROM settlement_break WHERE state = 'RESOLVING'", Long.class)
                == 0);
    }

    private void awaitMoment(Moment moment, PaymentTenant tenant) throws InterruptedException {
        if (moment.sql == null) {
            await(() -> postingsInLedger(tenant) >= moment.count);
        } else {
            JdbcTemplate database = stack.reconciliationDb();
            await(() -> database.queryForObject(moment.sql, Long.class, tenant.id) >= moment.count);
        }
    }

    /** Returns how many postings the ledger has that the killed process couldn't save as done. */
    private long reportKill(Moment moment, PaymentTenant tenant) {
        JdbcTemplate database = stack.reconciliationDb();
        List<String> steps = database.queryForList(
                "SELECT step_name FROM batch_step_execution WHERE status = 'STARTED' ORDER BY step_execution_id DESC"
                        + " LIMIT 1",
                String.class);
        String day = database.queryForObject(
                "SELECT state FROM settlement_day WHERE tenant_id = ?", String.class, tenant.id);
        long unsaved = postingsInLedger(tenant)
                - database.queryForObject(
                        "SELECT count(*) FROM ledger_posting WHERE tenant_id = ? AND state = 'POSTED'",
                        Long.class,
                        tenant.id);
        System.out.printf(
                "RECON killed when %s: day %s, in step %s, %d postings in the ledger that weren't saved%n",
                moment, day, steps, unsaved);
        assertThat(day).as("a kill after the end of the run proves nothing").isEqualTo("RUNNING");
        return unsaved;
    }

    private long postingsInLedger(PaymentTenant tenant) {
        return stack.ledgerDb()
                .queryForObject(
                        "SELECT count(*) FROM ledger_transaction WHERE tenant_id = ?"
                                + " AND type IN ('SETTLEMENT', 'ADJUSTMENT')",
                        Long.class,
                        tenant.id);
    }

    private interface Condition {
        boolean holds();
    }

    /** Looks without a pause: a kill has to hit a phase that lasts only a moment. */
    private static void await(Condition condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.holds()) {
            assertThat(System.nanoTime()).as("still waiting").isLessThan(deadline);
            Thread.sleep(1);
        }
    }
}
