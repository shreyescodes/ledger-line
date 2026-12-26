package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.FakeLedger.Leg.credit;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.debit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.reconciliation.Company.Line;
import dev.ledgerline.reconciliation.Faults.Fault;
import dev.ledgerline.reconciliation.application.BreakService;
import dev.ledgerline.reconciliation.application.BreakStore.Filter;
import dev.ledgerline.reconciliation.application.DayStore;
import dev.ledgerline.reconciliation.application.DayStore.Day;
import dev.ledgerline.reconciliation.application.DayStore.State;
import dev.ledgerline.reconciliation.application.Payments.Status;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.application.ReportStore;
import dev.ledgerline.reconciliation.application.TenantLock;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.LedgerTransaction;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.ReconciliationException.DayNotOver;
import dev.ledgerline.reconciliation.domain.ReconciliationException.OutOfOrder;
import dev.ledgerline.reconciliation.domain.Resolution;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.SystemAccount;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Which day is next, which files are taken, and what the days say about unknown payments. */
@ReconciliationIntegrationTest
class DaysIntegrationTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");
    /** The clock says that today is the 10th. */
    private static final LocalDate YESTERDAY = LocalDate.parse("2026-11-09");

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
    private DayStore days;

    @Autowired
    private ReportStore reports;

    @Autowired
    private BreakService breaks;

    @Autowired
    private TenantLock lock;

    @Autowired
    private JdbcTemplate jdbc;

    private Company acme;

    @BeforeEach
    void open() {
        acme = new Company(ledger, payments, psp);
    }

    @AfterEach
    void behave() {
        faults.clear();
        ledger.postOn(null);
    }

    // --- order ---

    @Test
    void daysComeOneAfterTheOther() {
        acme.deliver(DAY);
        acme.deliver(DAY.plusDays(1));
        reconcile(DAY);

        assertThatThrownBy(() -> reconcile(DAY.plusDays(2)))
                .isInstanceOf(OutOfOrder.class)
                .hasMessage("the next day to reconcile is 2026-11-03, not 2026-11-04");
        assertThatThrownBy(() -> reconcile(DAY.minusDays(1))).isInstanceOf(OutOfOrder.class);
        reconcile(DAY.plusDays(1));
        reconcile(DAY);

        assertThat(days.latest(acme.tenant, 10))
                .extracting(Day::date, Day::state)
                .containsExactly(tuple(DAY.plusDays(1), State.COMPLETED), tuple(DAY, State.COMPLETED));
    }

    @Test
    void onlyDaysThatAreOver() {
        assertThatThrownBy(() -> reconcile(YESTERDAY.plusDays(1)))
                .isInstanceOf(DayNotOver.class)
                .hasMessage("2026-11-10 isn't over yet");

        assertThat(days.latest(acme.tenant, 10)).isEmpty();
    }

    @Test
    void aDayWaitsForItsFile() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);

        assertThatThrownBy(() -> reconcile(DAY)).hasMessage("the PSP has no settlement file for 2026-11-02 yet");

        assertThat(day(DAY).state()).isEqualTo(State.FAILED);
        assertThat(day(DAY).failure()).isEqualTo("the PSP has no settlement file for 2026-11-02 yet");
        assertThatThrownBy(() -> reconcile(DAY.plusDays(1))).isInstanceOf(OutOfOrder.class);

        acme.deliver(DAY, topUp);
        reconcile(DAY);

        assertThat(day(DAY).state()).isEqualTo(State.COMPLETED);
        assertThat(day(DAY).failure()).isNull();
    }

    /**
     * The payout for a day, what was parked and what people resolved is recorded the morning after. All
     * of that is in the books of the next day, and none of it is something the PSP has to explain.
     */
    @Test
    void ourOwnPostingsAreNoNewDifferences() {
        LocalDate nextDay = DAY.plusDays(1);
        ledger.postOn(nextDay);
        acme.deliver(DAY, acme.topUp(DAY, acme.alice, 1_000), Company.unannounced(300));
        acme.deliver(nextDay);
        reconcile(DAY);
        SettlementBreak found =
                breaks.list(acme.tenant, new Filter(null, null, null, null, 10)).getFirst();
        SettlementBreak resolved =
                breaks.resolve(acme.tenant, found.id(), toWriteOff(), "asha", "nobody ever asked for it");
        assertThat(resolved.state()).isEqualTo(SettlementBreak.State.RESOLVED);
        assertThat(ledger.recorded(acme.tenant, nextDay, null, 10))
                .extracting(LedgerTransaction::type)
                .containsExactlyInAnyOrder("SETTLEMENT", "ADJUSTMENT", "ADJUSTMENT");

        reconcile(nextDay);

        assertThat(reports.result(acme.tenant, nextDay).breaks()).isEmpty();
        assertThat(reports.result(acme.tenant, nextDay).totals())
                .allSatisfy(total -> assertThat(total.booked()).isZero());
        assertThat(acme.balance(acme.own("PSP_CLEARING"))).isZero();
        assertThat(acme.balance(acme.own("SUSPENSE"))).isZero();
    }

    private static Resolution toWriteOff() {
        return new Resolution.Move(List.of(
                new Resolution.Move.Destination(CurrencyCode.of("INR"), new AccountRef.Own(SystemAccount.WRITE_OFF))));
    }

    // --- files ---

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            cut off after a line      | the settlement file was cut off after 2 lines
            cut off inside a line     | line 2 of the settlement file: it has 4 columns instead of 6
            one line less             | the settlement file has 1 lines and says it has 2
            another day               | line 1 of the settlement file: it is for 2026-11-01 and not for 2026-11-02
            an amount with a fraction | line 1 of the settlement file: amount '1000.5'
            something after the end   | the settlement file goes on after its end
            Latin-1                   | the settlement file isn't UTF-8 text
            empty                     | the settlement file was cut off after 0 lines
            """)
    void aBadFileIsNotUsedAtAll(String defect, String complaint) {
        Line first = acme.topUp(DAY, acme.alice, 1_000);
        Line second = acme.topUp(DAY, acme.bob, 2_000);
        String good = Company.csv(DAY, first, second);
        psp.deliver(
                acme.tenant,
                DAY,
                switch (defect) {
                    case "cut off after a line" -> utf8(good.replace("#END 2\n", ""));
                    case "cut off inside a line" -> utf8(good.substring(0, good.indexOf(",2000,INR")));
                    case "one line less" -> utf8(good.replaceFirst("(?m)^.*,1000,INR\n", ""));
                    case "another day" -> utf8(good.replaceFirst("(?m)^2026-11-02", "2026-11-01"));
                    case "an amount with a fraction" -> utf8(good.replace(",1000,", ",1000.5,"));
                    case "something after the end" -> utf8(good + good);
                    case "Latin-1" ->
                        good.replace("PAY_IN,2000", "PAY_\u00cfN,2000").getBytes(StandardCharsets.ISO_8859_1);
                    case "empty" -> new byte[0];
                    default -> throw new IllegalArgumentException(defect);
                });
        int postings = ledger.transactions(acme.tenant).size();

        assertThatThrownBy(() -> reconcile(DAY)).hasMessageContaining(complaint);

        assertThat(day(DAY).state()).isEqualTo(State.FAILED);
        assertThat(day(DAY).failure()).contains(complaint);
        assertThat(day(DAY).file()).isNull();
        assertThat(importedLines()).isZero();
        assertThat(ledger.transactions(acme.tenant)).hasSize(postings);

        psp.deliver(acme.tenant, DAY, utf8(good));
        reconcile(DAY);

        assertThat(reports.result(acme.tenant, DAY).matched()).isEqualTo(2);
        assertThat(reports.result(acme.tenant, DAY).breaks()).isEmpty();
    }

    /** Half of the first file may be in our tables already. Mixing two files would be nobody's file. */
    @Test
    void theFileMustNotChangeOnceItIsInUse() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, topUp);
        faults.atNext("ledger.recorded", Fault.CRASH_BEFORE);
        assertThatThrownBy(() -> reconcile(DAY)).hasMessageContaining("simulated crash");
        // Before the import was finished, or it wouldn't be downloaded again.
        jdbc.update("""
                UPDATE batch_step_execution SET status = 'FAILED' WHERE step_name = 'importLines' AND job_execution_id =
                    (SELECT max(job_execution_id) FROM batch_job_execution_params WHERE parameter_value = ?)
                """, acme.tenant.toString());
        acme.deliver(DAY, topUp.withAmount(2_000));

        assertThatThrownBy(() -> reconcile(DAY))
                .hasMessageContaining("the PSP changed the settlement file for 2026-11-02");

        acme.deliver(DAY, topUp);
        reconcile(DAY);
        assertThat(reports.result(acme.tenant, DAY).breaks()).isEmpty();
        assertThat(importedLines()).isEqualTo(1);
    }

    @Test
    void anImportedFileIsNotDownloadedAgain() {
        acme.deliver(DAY, acme.topUp(DAY, acme.alice, 1_000));
        faults.atNext("ledger.post", Fault.CRASH_BEFORE);
        assertThatThrownBy(() -> reconcile(DAY)).hasMessageContaining("simulated crash");
        int downloads = psp.downloads();

        reconcile(DAY);

        assertThat(psp.downloads()).isEqualTo(downloads);
    }

    @Test
    void noFileStaysOnTheDisk() throws IOException {
        // A day that nobody else uses, not even another run on this machine: the directory is shared.
        LocalDate day = LocalDate.EPOCH.plusDays(ThreadLocalRandom.current().nextInt(18_000));
        acme.deliver(day, acme.topUp(day, acme.alice, 1_000));
        faults.atNext("ledger.recorded", Fault.CRASH_BEFORE);
        assertThatThrownBy(() -> reconcile(day)).hasMessageContaining("simulated crash");
        assertThat(downloaded(day)).isEmpty();

        reconcile(day);

        assertThat(downloaded(day)).isEmpty();
    }

    // --- one at a time ---

    @Test
    void onlyOneRunWorksOnATenant() {
        acme.deliver(DAY);
        Company other = new Company(ledger, payments, psp);
        other.deliver(DAY);

        boolean held = lock.whileHeld(acme.tenant, () -> {
            assertThat(reconciliation.reconcile(acme.tenant, DAY)).isFalse();
            assertThat(reconciliation.reconcile(other.tenant, DAY)).isTrue();
        });

        assertThat(held).isTrue();
        assertThat(days.find(acme.tenant, DAY)).isEmpty();
        reconcile(DAY);
    }

    @Test
    void aFailedRunLetsGoOfTheTenant() {
        assertThatThrownBy(() -> reconcile(DAY)).hasMessageContaining("no settlement file");

        assertThat(lock.whileHeld(acme.tenant, () -> {})).isTrue();
    }

    // --- by itself ---

    @Test
    void catchesUpWithEveryDayForEverybody() {
        psp.clear();
        Company newcomer = new Company(ledger, payments, psp);
        Company unlucky = new Company(ledger, payments, psp);
        for (LocalDate day = YESTERDAY.minusDays(3); !day.isAfter(YESTERDAY); day = day.plusDays(1)) {
            acme.deliver(day);
            unlucky.deliver(day);
        }
        newcomer.deliver(YESTERDAY);
        psp.deliver(unlucky.tenant, YESTERDAY.minusDays(1), "not a settlement file");
        reconcile(YESTERDAY.minusDays(3));
        assertThat(reconciliation.reconcile(unlucky.tenant, YESTERDAY.minusDays(3)))
                .isTrue();

        reconciliation.catchUp();

        assertThat(states(acme)).containsExactly(State.COMPLETED, State.COMPLETED, State.COMPLETED, State.COMPLETED);
        assertThat(states(newcomer))
                .as("a new tenant starts with the latest day")
                .containsExactly(State.COMPLETED);
        assertThat(states(unlucky)).containsExactly(State.FAILED, State.COMPLETED, State.COMPLETED);

        unlucky.deliver(YESTERDAY.minusDays(1));
        reconciliation.catchUp();

        assertThat(states(unlucky)).containsExactly(State.COMPLETED, State.COMPLETED, State.COMPLETED, State.COMPLETED);
    }

    // --- payments without an outcome (I15) ---

    @Test
    void aPaymentInNoFileNeverHappened() {
        Line lost = lostPayment(DAY);
        deliverNothing(DAY, 3);

        reconcile(DAY);
        reconcile(DAY.plusDays(1));

        assertThat(payments.told(lost.paymentId())).containsExactly("NOT_YET", "NOT_YET");
        assertThat(day(DAY.plusDays(1)).unresolvedPayments()).isEqualTo(1);

        reconcile(DAY.plusDays(2));

        assertThat(payments.told(lost.paymentId())).containsExactly("NOT_YET", "NOT_YET", "NEVER");
        assertThat(payments.status(lost.paymentId())).isEqualTo(Status.FAILED);
        assertThat(day(DAY.plusDays(2)).unresolvedPayments()).isZero();
    }

    /** It could be in the file of a day that we never read. */
    @Test
    void aPaymentFromBeforeOurFirstDayStaysUnknown() {
        Line lost = lostPayment(DAY.minusDays(1));
        deliverNothing(DAY, 4);

        for (int day = 0; day < 4; day++) {
            reconcile(DAY.plusDays(day));
        }

        assertThat(payments.told(lost.paymentId())).containsOnly("NOT_YET").hasSize(4);
        assertThat(day(DAY.plusDays(3)).unresolvedPayments()).isEqualTo(1);
    }

    /** The PSP settled something, only not what we asked for. Then "never" would be wrong. */
    @Test
    void aPaymentThatSettledWithAnotherAmountStaysUnknown() {
        Line lost = lostPayment(DAY);
        acme.deliver(DAY, lost.withAmount(999));
        deliverNothing(DAY.plusDays(1), 3);

        for (int day = 0; day < 4; day++) {
            reconcile(DAY.plusDays(day));
        }

        assertThat(payments.told(lost.paymentId())).containsExactly("SETTLED");
        assertThat(payments.status(lost.paymentId())).isEqualTo(Status.UNKNOWN);
        assertThat(reports.result(acme.tenant, DAY).breaks()).isEqualTo(Map.of(Reason.MISSING_IN_LEDGER, 1));
        assertThat(acme.balance(acme.own("PSP_CLEARING"))).isZero();
        assertThat(day(DAY.plusDays(3)).unresolvedPayments()).isEqualTo(1);
    }

    private Line lostPayment(LocalDate day) {
        return acme.unknown(
                day, "TOP_UP", "PAY_IN", 1_000, debit(acme.own("PSP_CLEARING"), 1_000), credit(acme.alice, 1_000));
    }

    private void deliverNothing(LocalDate from, int howManyDays) {
        from.datesUntil(from.plusDays(howManyDays)).forEach(acme::deliver);
    }

    private void reconcile(LocalDate day) {
        assertThat(reconciliation.reconcile(acme.tenant, day)).isTrue();
    }

    private Day day(LocalDate day) {
        return days.find(acme.tenant, day).orElseThrow();
    }

    /** Newest first. */
    private List<State> states(Company company) {
        return days.latest(company.tenant, 10).stream().map(Day::state).toList();
    }

    private int importedLines() {
        return jdbc.queryForObject(
                "SELECT count(*) FROM settlement_line WHERE tenant_id = ?", Integer.class, acme.tenant.value());
    }

    private static List<Path> downloaded(LocalDate day) throws IOException {
        List<Path> found = new ArrayList<>();
        try (DirectoryStream<Path> files =
                Files.newDirectoryStream(Path.of(System.getProperty("java.io.tmpdir")), "settlement-" + day + "-*")) {
            files.forEach(found::add);
        }
        return found;
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
