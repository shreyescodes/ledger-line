package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.FakeLedger.Leg.credit;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.reconciliation.Company.Line;
import dev.ledgerline.reconciliation.Faults.Fault;
import dev.ledgerline.reconciliation.application.BreakStore.Filter;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.domain.LedgerTransaction;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A run can stop anywhere. The next one goes on, and in the end everything is as if nothing had
 * happened: the same breaks, and the same postings, each one once.
 */
@ReconciliationIntegrationTest
@Timeout(120)
class RestartIntegrationTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePayments payments;

    @Autowired
    private FakePsp psp;

    @Autowired
    private Faults faults;

    @Autowired
    private ReconciliationService reconciliation;

    @Autowired
    private InScope.Reports reports;

    @Autowired
    private InScope.Breaks breaks;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void behave() {
        faults.clear();
    }

    /** One call after the other goes wrong, each time for a new company with the same day. */
    @ParameterizedTest
    @EnumSource(Fault.class)
    void aFailureAnywhereChangesNothing(Fault fault) {
        Outcome expected = run(companyWithATroubledDay());
        assertThat(expected.breaks()).hasSize(6);

        Set<String> failed = new HashSet<>();
        for (int call = 1; ; call++) {
            Company company = companyWithATroubledDay();
            faults.at(call, fault);
            boolean stopped = false;
            try {
                assertThat(reconciliation.reconcile(company.tenant, DAY)).isTrue();
            } catch (RuntimeException e) {
                stopped = true;
            }
            String failedCall = faults.failedCall();
            faults.clear();
            if (failedCall == null) {
                assertThat(stopped).isFalse();
                break;
            }
            failed.add(failedCall);
            boolean crash = fault == Fault.CRASH_BEFORE || fault == Fault.CRASH_AFTER;
            assertThat(stopped)
                    .as("a hiccup at %s is tried again, a crash is not", failedCall)
                    .isEqualTo(crash);
            if (crash) {
                leaveAsKilled(company);
            }

            assertThat(run(company)).as("after call %s, %s", call, failedCall).isEqualTo(expected);
        }
        assertThat(failed)
                .contains(
                        "psp.download",
                        "ledger.recorded",
                        "payments.withPspRef",
                        "payments.settled",
                        "payments.find",
                        "ledger.withReference",
                        "ledger.post",
                        "payments.unresolved",
                        "payments.notYet");
    }

    /** Spring Batch marks a run that it recovered. That mark must not stop the next recovery. */
    @Test
    void aRunCanBeKilledAgainAndAgain() {
        Outcome expected = run(companyWithATroubledDay());
        Company company = companyWithATroubledDay();

        for (int call = 1; call <= 6; call++) {
            faults.at(call, Fault.CRASH_AFTER);
            assertThatThrownBy(() -> reconciliation.reconcile(company.tenant, DAY))
                    .hasMessageContaining("simulated crash");
            leaveAsKilled(company);
        }
        faults.clear();

        assertThat(run(company)).isEqualTo(expected);
    }

    /** The ledger forgets keys after a week. The reference still finds the posting. */
    @Test
    void nothingIsPostedTwiceEvenIfTheLedgerForgotTheKey() {
        Outcome expected = run(companyWithATroubledDay());
        Company company = companyWithATroubledDay();
        faults.atNext("ledger.post", Fault.CRASH_AFTER);

        assertThatThrownBy(() -> reconciliation.reconcile(company.tenant, DAY))
                .hasMessageContaining("simulated crash at ledger.post");
        leaveAsKilled(company);
        ledger.forgetKeys();

        assertThat(run(company)).isEqualTo(expected);
    }

    /** A lost connection during a commit leaves Spring Batch unsure what was saved. */
    @Test
    void aRunWithACommitInDoubtGoesOn() {
        Outcome expected = run(companyWithATroubledDay());
        Company company = companyWithATroubledDay();
        faults.at(4, Fault.CRASH_BEFORE);
        assertThatThrownBy(() -> reconciliation.reconcile(company.tenant, DAY)).hasMessageContaining("simulated crash");
        faults.clear();
        long execution = lastExecution(company);
        jdbc.update(
                "UPDATE batch_step_execution SET status = 'UNKNOWN' WHERE job_execution_id = ? AND status = 'FAILED'",
                execution);
        jdbc.update("UPDATE batch_job_execution SET status = 'UNKNOWN' WHERE job_execution_id = ?", execution);

        assertThat(run(company)).isEqualTo(expected);
    }

    @Test
    void aDayThatIsDoneIsNotDoneAgain() {
        Company company = companyWithATroubledDay();
        Outcome first = run(company);
        int downloads = psp.downloads();

        assertThat(run(company)).isEqualTo(first);

        assertThat(psp.downloads()).isEqualTo(downloads);
    }

    /**
     * Makes the database look as if the process had been killed: it had no chance to write down that
     * the run failed.
     */
    private void leaveAsKilled(Company company) {
        long execution = lastExecution(company);
        jdbc.update("""
                UPDATE batch_step_execution SET status = 'STARTED', exit_code = 'EXECUTING', end_time = NULL
                WHERE job_execution_id = ? AND status = 'FAILED'
                """, execution);
        jdbc.update("""
                UPDATE batch_job_execution SET status = 'STARTED', exit_code = 'UNKNOWN', end_time = NULL
                WHERE job_execution_id = ? AND status = 'FAILED'
                """, execution);
        jdbc.update("""
                UPDATE settlement_day SET state = 'RUNNING', failure = NULL WHERE tenant_id = ? AND state = 'FAILED'
                """, company.tenant.value());
    }

    private long lastExecution(Company company) {
        return jdbc.queryForObject(
                "SELECT max(job_execution_id) FROM batch_job_execution_params WHERE parameter_value = ?",
                Long.class,
                company.tenant.toString());
    }

    /** Everything that can be wrong on one day, in a file that needs several chunks. */
    private Company companyWithATroubledDay() {
        Company company = new Company(ledger, payments, psp);
        UUID clearing = company.own("PSP_CLEARING");
        Line first = company.topUp(DAY, company.alice, 100_000);
        Line second = company.topUp(DAY, company.alice, 20_000);
        Line third = company.topUp(DAY, company.bob, 3_000);
        company.topUp(DAY, company.bob, 500);
        Line lostId = company.topUp(DAY, company.bob, 700);
        Line onUs = company.transfer(DAY, 40);
        Line payout = company.payout(DAY, 6_000);
        Line sale = company.pay(DAY, "PAYMENT", "PAY_IN", 9_000, debit(clearing, 9_000), credit(company.chai, 9_000));
        Line unknown =
                company.unknown(DAY, "TOP_UP", "PAY_IN", 8_000, debit(clearing, 8_000), credit(company.bob, 8_000));
        company.unknown(DAY, "TOP_UP", "PAY_IN", 1_234, debit(clearing, 1_234), credit(company.bob, 1_234));
        Line dispute = new Line(UUID.randomUUID().toString(), sale.paymentId(), "CHARGEBACK", 9_000, "INR");
        ledger.record(
                company.tenant,
                "TRANSFER",
                UUID.randomUUID().toString(),
                Company.noon(DAY),
                debit(company.alice, 5),
                credit(company.bob, 5));
        company.deliver(
                DAY,
                first.withAmount(100_100),
                second,
                third.withCurrency("USD"),
                second,
                lostId.withoutPaymentId(),
                onUs,
                payout,
                sale,
                unknown,
                dispute,
                Company.unannounced(30_000));
        return company;
    }

    /**
     * What came out, without ids.
     *
     * @param postings how often each kind of transaction is in the ledger
     */
    private record Outcome(List<String> breaks, Map<String, Integer> postings, List<Long> balances, String report) {}

    private Outcome run(Company company) {
        assertThat(reconciliation.reconcile(company.tenant, DAY)).isTrue();
        List<String> found = breaks.list(company.tenant, new Filter(null, null, null, null, 100)).stream()
                .map(one -> one.reason() + " " + one.state() + " " + one.parked() + " "
                        + breaks.history(one).size())
                .sorted()
                .toList();
        Map<String, Integer> postings = new TreeMap<>();
        Set<String> own = new HashSet<>();
        for (LedgerTransaction transaction : ledger.transactions(company.tenant)) {
            postings.merge(transaction.type() + " " + transaction.entries(), 1, Integer::sum);
            if (transaction.type().equals("SETTLEMENT") || transaction.type().equals("ADJUSTMENT")) {
                assertThat(own.add(transaction.reference()))
                        .as("%s is there once", transaction.reference())
                        .isTrue();
            }
        }
        List<Long> balances = new ArrayList<>();
        for (String account : List.of("PSP_CLEARING", "SUSPENSE", "SETTLEMENT_BANK")) {
            balances.add(ledger.balance(company.own(account)));
            balances.add(ledger.balance(company.own(account, "USD")));
        }
        balances.add(ledger.balance(company.alice));
        balances.add(ledger.balance(company.bob));
        ReportStore.Result result = reports.result(company.tenant, DAY);
        String report = result.matched() + " " + new TreeMap<>(result.breaks()) + " "
                + result.totals().stream()
                        .map(total -> List.of(
                                total.opening(), total.booked(), total.settled(), total.parked(), total.closing()))
                        .toList();
        return new Outcome(found, postings, balances, report);
    }
}
