package dev.ledgerline.reconciliation;

import static dev.ledgerline.reconciliation.Company.unannounced;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.credit;
import static dev.ledgerline.reconciliation.FakeLedger.Leg.debit;
import static dev.ledgerline.reconciliation.Ops.moveTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.reconciliation.Company.Line;
import dev.ledgerline.reconciliation.Faults.Fault;
import dev.ledgerline.reconciliation.Ops.Answer;
import dev.ledgerline.reconciliation.application.BreakStore.Filter;
import dev.ledgerline.reconciliation.application.ReconciliationService;
import dev.ledgerline.reconciliation.domain.Reason;
import dev.ledgerline.reconciliation.domain.SettlementBreak;
import dev.ledgerline.reconciliation.domain.SettlementBreak.State;
import dev.ledgerline.testsupport.audit.AuditLogTable;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** What people do about breaks, through the API, and what the audit trail says afterwards. */
@ReconciliationIntegrationTest
class ResolutionIntegrationTest {

    private static final LocalDate DAY = LocalDate.parse("2026-11-02");
    private static final String WRITE_OFF =
            "{'action':'MOVE','destinations':[{'currency':'INR','writeOff':true}],'note':'too small to chase'}";
    private static final String ACCEPT = "{'action':'ACCEPT','note':'the books are right'}";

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
    private InScope.Breaks breaks;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    private Company acme;
    private Ops asha;

    @BeforeEach
    void open() {
        acme = new Company(ledger, payments, psp);
        asha = new Ops(port, acme.tenant, "asha");
    }

    @AfterEach
    void behave() {
        faults.clear();
        ledger.close(false);
    }

    // --- the four ways ---

    @Test
    void movesTheMoneyToItsOwner() {
        SettlementBreak found = unknownMoney(1_000);

        Answer answer = asha.resolve(found.id(), moveTo(acme.bob, "ticket 4711"));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(answer.body().get("status").asString()).isEqualTo("RESOLVED");
        assertThat(answer.body().at("/resolution/by").asString()).isEqualTo("asha");
        assertThat(answer.body().at("/resolution/note").asString()).isEqualTo("ticket 4711");
        assertThat(answer.body().at("/resolution/at").asString()).isEqualTo("2026-11-10T06:00:00Z");
        assertThat(history(answer))
                .containsExactly("reconciliation OPENED", "asha RESOLUTION_REQUESTED", "asha RESOLVED");
        assertThat(acme.balance(acme.bob)).isEqualTo(1_000);
        assertSuspense(0);
        assertThat(audited()).containsExactly("asha PUT /v1/breaks/{breakId}/resolution break " + found.id());
    }

    @Test
    void writesItOff() {
        SettlementBreak found = missingInPsp(1_000);

        assertThat(asha.resolve(found.id(), WRITE_OFF).status()).isEqualTo(200);

        assertThat(acme.balance(acme.own("WRITE_OFF"))).as("an expense").isEqualTo(1_000);
        assertSuspense(0);
    }

    @Test
    void movesEachCurrencySomewhere() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY, topUp.withCurrency("USD"));
        SettlementBreak found = only(Reason.CURRENCY_MISMATCH);
        UUID dollars = ledger.open(acme.tenant, "MERCHANT", "USD");

        assertThat(asha.resolve(found.id(), WRITE_OFF).problem()).isEqualTo("invalid-resolution");
        Answer answer = asha.resolve(found.id(), """
                {'action':'MOVE','note':'paid in dollars','destinations':[
                    {'currency':'USD','accountId':'%s'}, {'currency':'INR','writeOff':true}]}""".formatted(dollars));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(ledger.balance(dollars)).isEqualTo(-1_000);
        assertSuspense(0);
        assertThat(ledger.balance(acme.own("SUSPENSE", "USD"))).isZero();
    }

    /** The line came after we had given it up: one break for each side, with the same money. */
    @Test
    void offsetsTwoBreaksAgainstEachOther() {
        Line topUp = acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY);
        acme.deliver(DAY.plusDays(1));
        acme.deliver(DAY.plusDays(2));
        acme.deliver(DAY.plusDays(3), topUp);
        for (int day = 0; day <= 3; day++) {
            assertThat(reconciliation.reconcile(acme.tenant, DAY.plusDays(day))).isTrue();
        }
        List<SettlementBreak> both = all();
        assertThat(both).hasSize(2);
        int postings = ledger.transactions(acme.tenant).size();
        String offset = "{'action':'OFFSET','otherBreakId':'%s','note':'the same payment'}";

        Answer answer = asha.resolve(
                both.getLast().id(), offset.formatted(both.getFirst().id()));
        Answer again = asha.resolve(
                both.getLast().id(), offset.formatted(both.getFirst().id()));

        assertThat(answer.status()).isEqualTo(200);
        assertThat(again.body()).isEqualTo(answer.body());
        assertThat(all()).extracting(SettlementBreak::state).containsOnly(State.RESOLVED);
        assertThat(ledger.transactions(acme.tenant))
                .as("suspense was zero already")
                .hasSize(postings);
        assertThat(audited())
                .as("one entry for each break, and none for the second try")
                .containsExactlyInAnyOrder(
                        "asha PUT /v1/breaks/{breakId}/resolution break "
                                + both.getFirst().id(),
                        "asha PUT /v1/breaks/{breakId}/resolution break "
                                + both.getLast().id());
    }

    /** Nothing is parked for a payment on us, but Bob got a rupee more than the PSP says. */
    @Test
    void correctsTheBooksOrAcceptsThem() {
        acme.topUp(DAY.minusDays(1), acme.alice, 10_000);
        Line first = acme.transfer(DAY, 1_000);
        Line second = acme.transfer(DAY, 2_000);
        acme.deliver(DAY, first.withAmount(900), second.withAmount(1_900));
        reconcile();
        List<SettlementBreak> both = all();
        assertThat(both).extracting(SettlementBreak::reason).containsOnly(Reason.AMOUNT_MISMATCH);

        Answer corrected = asha.resolve(both.getFirst().id(), """
                {'action':'CORRECT','debitAccountId':'%s','creditAccountId':'%s','amount':100,'currency':'INR',
                 'note':'Alice pays what the PSP says'}""".formatted(acme.bob, acme.alice));
        Answer accepted = asha.resolve(both.getLast().id(), ACCEPT);

        assertThat(corrected.status()).isEqualTo(200);
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(history(accepted)).containsExactly("reconciliation OPENED", "asha RESOLVED");
        assertThat(acme.balance(acme.bob)).isEqualTo(2_900);
        assertThat(acme.balance(acme.alice)).isEqualTo(7_100);
    }

    // --- what doesn't fit ---

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {'action':'ACCEPT','note':'n'}                                                              | 422 | invalid-resolution
            {'action':'MOVE','destinations':[{'currency':'USD','writeOff':true}],'note':'n'}            | 422 | invalid-resolution
            {'action':'MOVE','destinations':[{'currency':'INR','accountId':'CLEARING'}],'note':'n'}     | 422 | invalid-resolution
            {'action':'MOVE','destinations':[{'currency':'INR','accountId':'SUSPENSE'}],'note':'n'}     | 422 | invalid-resolution
            {'action':'MOVE','destinations':[{'currency':'INR','accountId':'NOBODY'}],'note':'n'}       | 422 | invalid-resolution
            {'action':'OFFSET','otherBreakId':'SELF','note':'n'}                                        | 422 | invalid-resolution
            {'action':'OFFSET','otherBreakId':'NOBODY','note':'n'}                                      | 404 | unknown-break
            {'action':'MOVE','destinations':[{'currency':'INR'}],'note':'n'}                            | 422 | invalid-value
            {'action':'MOVE','destinations':[{'currency':'XXQ','writeOff':true}],'note':'n'}            | 422 | invalid-value
            """)
    void aResolutionHasToFitTheBreak(String request, int status, String problem) {
        SettlementBreak found = unknownMoney(1_000);

        Answer answer = asha.resolve(
                found.id(),
                request.replace("CLEARING", acme.own("PSP_CLEARING").toString())
                        .replace("SUSPENSE", acme.own("SUSPENSE").toString())
                        .replace("NOBODY", UUID.randomUUID().toString())
                        .replace("SELF", found.id().toString()));

        assertThat(answer.status()).isEqualTo(status);
        assertThat(answer.problem()).isEqualTo(problem);
        assertThat(only(Reason.MISSING_IN_LEDGER).state()).isEqualTo(State.OPEN);
        assertSuspense(1_000);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {'action':'ACCEPT'}
            {'action':'ACCEPT','note':' '}
            {'action':'FORGET','note':'n'}
            {'note':'n'}
            {'action':'MOVE','destinations':[],'note':'n'}
            {'action':'MOVE','destinations':[null],'note':'n'}
            {'action':'MOVE','destinations':[{'currency':'rupees','writeOff':true}],'note':'n'}
            {'action':'OFFSET','note':'n'}
            {'action':'CORRECT','debitAccountId':'x','creditAccountId':'y','amount':1,'currency':'INR','note':'n'}
            nonsense
            """)
    void aRequestHasToBeComplete(String request) {
        SettlementBreak found = unknownMoney(1_000);

        assertThat(asha.resolve(found.id(), request).status()).isEqualTo(400);

        assertThat(only(Reason.MISSING_IN_LEDGER).state()).isEqualTo(State.OPEN);
    }

    @Test
    void twoBreaksOnlyOffsetIfTheyCancelOut() {
        acme.deliver(DAY, unannounced(1_000), unannounced(1_000));
        reconcile();
        List<SettlementBreak> both = all();

        Answer answer = asha.resolve(
                both.getFirst().id(),
                "{'action':'OFFSET','otherBreakId':'%s','note':'n'}"
                        .formatted(both.getLast().id()));

        assertThat(answer.problem()).isEqualTo("invalid-resolution");
        assertThat(answer.body().get("detail").asString()).contains("don't cancel out");
    }

    @Test
    void aTimingDifferenceResolvesItself() {
        acme.topUp(DAY, acme.alice, 1_000);
        acme.deliver(DAY);
        SettlementBreak found = only(Reason.TIMING_DIFF);

        Answer answer = asha.resolve(found.id(), ACCEPT);

        assertThat(answer.status()).isEqualTo(409);
        assertThat(answer.problem()).isEqualTo("break-not-open");
    }

    // --- once, and only once ---

    @Test
    void theSameDecisionAgainChangesNothing() {
        SettlementBreak found = unknownMoney(1_000);
        Answer first = asha.resolve(found.id(), moveTo(acme.bob, "ticket 4711"));
        int postings = ledger.transactions(acme.tenant).size();

        Answer again = asha.resolve(found.id(), moveTo(acme.bob, "ticket 4711"));
        Answer other = asha.resolve(found.id(), moveTo(acme.alice, "ticket 4711"));
        Answer somebodyElse = new Ops(port, acme.tenant, "ravi").resolve(found.id(), moveTo(acme.bob, "ticket 4711"));

        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body()).isEqualTo(first.body());
        assertThat(List.of(other, somebodyElse)).allSatisfy(answer -> {
            assertThat(answer.status()).isEqualTo(409);
            assertThat(answer.problem()).isEqualTo("break-not-open");
            assertThat(answer.body().get("detail").asString()).contains("by asha");
        });
        assertThat(ledger.transactions(acme.tenant)).hasSize(postings);
    }

    @Test
    void twoPeopleAtTheSameTimeMoveItOnce() throws Exception {
        for (int round = 0; round < 20; round++) {
            acme = new Company(ledger, payments, psp);
            SettlementBreak found = unknownMoney(1_000);
            Ops ravi = new Ops(port, acme.tenant, "ravi");
            Ops mina = new Ops(port, acme.tenant, "mina");
            List<Integer> statuses = new ArrayList<>();
            try (ExecutorService people = Executors.newVirtualThreadPerTaskExecutor()) {
                Future<Answer> first = people.submit(() -> ravi.resolve(found.id(), moveTo(acme.bob, "for Bob")));
                Future<Answer> second = people.submit(() -> mina.resolve(found.id(), moveTo(acme.alice, "for Alice")));
                statuses.add(first.get().status());
                statuses.add(second.get().status());
            }

            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
            assertThat(acme.balance(acme.bob) + acme.balance(acme.alice)).isEqualTo(1_000);
            assertSuspense(0);
        }
    }

    // --- when the ledger says no, or nothing ---

    /** The PSP never got the money that Alice was credited, and she has spent it. */
    @Test
    void aRefusedResolutionCanBeDoneDifferently() {
        SettlementBreak found = missingInPsp(1_000);
        ledger.record(
                acme.tenant, "TRANSFER", "gift", Company.noon(DAY), debit(acme.alice, 1_000), credit(acme.bob, 1_000));

        Answer refused = asha.resolve(found.id(), moveTo(acme.alice, "take it back"));

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.problem()).isEqualTo("resolution-refused");
        assertThat(refused.body().get("detail").asString()).contains("not enough in");
        assertThat(asha.get("/v1/breaks/" + found.id()).body().get("status").asString())
                .isEqualTo("OPEN");

        Answer resolved = asha.resolve(found.id(), WRITE_OFF);

        assertThat(resolved.status()).isEqualTo(200);
        assertThat(history(resolved))
                .containsExactly(
                        "reconciliation OPENED",
                        "reconciliation RECLASSIFIED",
                        "asha RESOLUTION_REQUESTED",
                        "reconciliation RESOLUTION_REFUSED",
                        "asha RESOLUTION_REQUESTED",
                        "asha RESOLVED");
        assertSuspense(0);
    }

    @Test
    void aClosedLedgerOnlyDelaysADecision() {
        SettlementBreak found = unknownMoney(1_000);
        ledger.close(true);

        assertThat(asha.resolve(found.id(), moveTo(acme.bob, "for Bob")).status())
                .as("the account can't be checked, so nothing is decided")
                .isEqualTo(503);
        Answer answer = asha.resolve(found.id(), WRITE_OFF);

        assertThat(answer.status()).isEqualTo(202);
        assertThat(answer.body().get("status").asString()).isEqualTo("RESOLVING");
        assertThat(answer.body().at("/resolution/at").isNull()).isTrue();
        assertThat(asha.resolve(found.id(), WRITE_OFF).status()).isEqualTo(202);
        assertThat(asha.resolve(found.id(), ACCEPT).problem()).isEqualTo("break-not-open");

        breaks.finishResolutions(Duration.ZERO);
        assertThat(only(Reason.MISSING_IN_LEDGER).state()).isEqualTo(State.RESOLVING);
        ledger.close(false);
        breaks.finishResolutions(Duration.ofSeconds(1));
        assertThat(only(Reason.MISSING_IN_LEDGER).state())
                .as("the request that made it may still be at it")
                .isEqualTo(State.RESOLVING);
        breaks.finishResolutions(Duration.ZERO);

        assertThat(asha.resolve(found.id(), WRITE_OFF).status()).isEqualTo(200);
        assertSuspense(0);
    }

    @ParameterizedTest
    @CsvSource({"CRASH_BEFORE", "CRASH_AFTER", "UNAVAILABLE", "ANSWER_LOST"})
    void anInterruptedResolutionIsFinishedOnce(Fault fault) {
        SettlementBreak found = unknownMoney(1_000);
        faults.atNext("ledger.post", fault);

        Answer interrupted = asha.resolve(found.id(), WRITE_OFF);
        assertThat(interrupted.status()).isIn(202, 500);
        assertThat(only(Reason.MISSING_IN_LEDGER).state()).isEqualTo(State.RESOLVING);
        ledger.forgetKeys();
        breaks.finishResolutions(Duration.ZERO);
        breaks.finishResolutions(Duration.ZERO);

        SettlementBreak resolved = only(Reason.MISSING_IN_LEDGER);
        assertThat(resolved.state()).isEqualTo(State.RESOLVED);
        assertThat(resolved.decision().by()).isEqualTo("asha");
        assertSuspense(0);
        assertThat(acme.balance(acme.own("WRITE_OFF"))).isEqualTo(-1_000);
    }

    @Test
    void aResolutionThatIsRefusedInTheBackgroundOpensTheBreakAgain() {
        SettlementBreak found = missingInPsp(1_000);
        faults.atNext("ledger.post", Fault.UNAVAILABLE);
        assertThat(asha.resolve(found.id(), moveTo(acme.alice, "take it back")).status())
                .isEqualTo(202);
        ledger.record(
                acme.tenant, "TRANSFER", "gift", Company.noon(DAY), debit(acme.alice, 1_000), credit(acme.bob, 1_000));

        breaks.finishResolutions(Duration.ZERO);

        assertThat(only(Reason.MISSING_IN_PSP).state()).isEqualTo(State.OPEN);
        assertThat(only(Reason.MISSING_IN_PSP).decision()).isNull();
    }

    // --- the audit trail ---

    @Test
    void notesStayWithTheBreak() {
        SettlementBreak found = unknownMoney(1_000);

        Answer answer = asha.note(found.id(), "{\"note\":\"asked the PSP, ticket 12\"}");

        assertThat(answer.status()).isEqualTo(201);
        assertThat(answer.body().at("/history/1/note").asString()).isEqualTo("asked the PSP, ticket 12");
        assertThat(answer.body().at("/history/1/actor").asString()).isEqualTo("asha");
        assertThat(asha.note(found.id(), "{\"note\":\"\"}").status()).isEqualTo(400);
        assertThat(asha.note(UUID.randomUUID(), "{\"note\":\"n\"}").problem()).isEqualTo("unknown-break");
        assertThat(audited()).containsExactly("asha POST /v1/breaks/{breakId}/notes break " + found.id());
    }

    /** Somebody with the name the audit trail uses for the job could make their changes look automatic. */
    @Test
    void nobodyPassesForTheJobItself() {
        SettlementBreak found = unknownMoney(1_000);

        assertThat(new Ops(port, acme.tenant, "reconciliation")
                        .resolve(found.id(), WRITE_OFF)
                        .problem())
                .isEqualTo("invalid-value");
        assertThat(only(Reason.MISSING_IN_LEDGER).state()).isEqualTo(State.OPEN);
    }

    @Test
    void nobodyRewritesTheAuditTrail() {
        SettlementBreak found = unknownMoney(1_000);

        for (String statement : List.of(
                "UPDATE break_event SET note = 'nothing happened' WHERE break_id = ?",
                "DELETE FROM break_event WHERE break_id = ?")) {
            assertThatThrownBy(() -> jdbc.update(statement, found.id())).isInstanceOf(DataAccessException.class);
        }
        assertThat(breaks.history(found)).hasSize(1);
    }

    @Test
    void anotherTenantCannotSeeOrResolveIt() {
        SettlementBreak found = unknownMoney(1_000);
        Company other = new Company(ledger, payments, psp);
        Ops stranger = new Ops(port, other.tenant, "asha");

        assertThat(stranger.get("/v1/breaks/" + found.id()).problem()).isEqualTo("unknown-break");
        assertThat(stranger.resolve(found.id(), WRITE_OFF).problem()).isEqualTo("unknown-break");
        assertThat(stranger.get("/v1/breaks").body().get("items").isEmpty()).isTrue();
        assertThat(asha.resolve(found.id(), moveTo(other.bob, "not ours")).problem())
                .isEqualTo("invalid-resolution");
        assertSuspense(1_000);
    }

    private SettlementBreak unknownMoney(long amount) {
        acme.deliver(DAY, unannounced(amount));
        return only(Reason.MISSING_IN_LEDGER);
    }

    private SettlementBreak missingInPsp(long amount) {
        acme.topUp(DAY, acme.alice, amount);
        for (int day = 0; day < 3; day++) {
            acme.deliver(DAY.plusDays(day));
            assertThat(reconciliation.reconcile(acme.tenant, DAY.plusDays(day))).isTrue();
        }
        return only(Reason.MISSING_IN_PSP);
    }

    private void reconcile() {
        assertThat(reconciliation.reconcile(acme.tenant, DAY)).isTrue();
    }

    private List<SettlementBreak> all() {
        return breaks.list(acme.tenant, new Filter(null, null, null, null, 100));
    }

    /** The one break there is, once the day is reconciled. */
    private SettlementBreak only(Reason reason) {
        reconcile();
        List<SettlementBreak> found = all();
        assertThat(found).hasSize(1);
        assertThat(found.getFirst().reason()).isEqualTo(reason);
        return found.getFirst();
    }

    private void assertSuspense(long expected) {
        assertThat(acme.balance(acme.own("SUSPENSE"))).as("suspense").isEqualTo(expected);
    }

    /** "actor KIND" for every event. */
    private List<String> audited() {
        return new AuditLogTable(jdbc)
                .of(acme.tenant.value()).stream()
                        .map(entry -> entry.actorName() + " " + entry.action() + " " + entry.target())
                        .toList();
    }

    private static List<String> history(Answer answer) {
        return answer.body()
                .get("history")
                .valueStream()
                .map(event ->
                        event.get("actor").asString() + " " + event.get("kind").asString())
                .toList();
    }
}
