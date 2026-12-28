package dev.ledgerline.reconciliation.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.reconciliation.HttpStub;
import dev.ledgerline.reconciliation.HttpStub.Reply;
import dev.ledgerline.reconciliation.application.Ledger;
import dev.ledgerline.reconciliation.application.Payments.Status;
import dev.ledgerline.reconciliation.application.Unavailable;
import dev.ledgerline.reconciliation.domain.AccountRef;
import dev.ledgerline.reconciliation.domain.Posting;
import dev.ledgerline.reconciliation.domain.Side;
import dev.ledgerline.reconciliation.domain.TenantId;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** Which answers are final and which mean "try again". The real APIs are covered by the end-to-end tests. */
class HttpClientsTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final LocalDate DAY = LocalDate.parse("2026-11-02");
    private static final UUID ID = UUID.randomUUID();

    private final HttpStub server = new HttpStub(_ -> Reply.of(200, "{\"id\":\"%s\"}".formatted(ID)));
    private final HttpLedger ledger = new HttpLedger(client(server));
    private final HttpPayments payments = new HttpPayments(client(server));
    private final HttpPsp psp = new HttpPsp(client(server));

    @TempDir
    private Path directory;

    private static RestClient client(HttpStub server) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofMillis(300));
        return RestClient.builder()
                .baseUrl(server.url().toString())
                .requestFactory(factory)
                .build();
    }

    @AfterEach
    void stop() {
        server.close();
    }

    // --- the ledger ---

    @Test
    void postsWithTheReferenceAsKey() {
        assertThat(ledger.post(payout())).isEqualTo(ID);

        assertThat(server.requests)
                .extracting(HttpStub.Request::method, HttpStub.Request::path, HttpStub.Request::key)
                .containsExactly(
                        tuple("PUT", "/v1/system-accounts/SETTLEMENT_BANK/INR", null),
                        tuple("PUT", "/v1/system-accounts/PSP_CLEARING/INR", null),
                        tuple("POST", "/v1/transactions", "settlement-2026-11-02-INR"));
        assertThat(server.requests.getLast().body())
                .contains("\"type\":\"SETTLEMENT\"", "\"reference\":\"settlement-2026-11-02-INR\"");
    }

    @Test
    void looksUpOwnAccountsOnce() {
        var _ = ledger.post(payout());
        var _ = ledger.post(payout());

        assertThat(server.requests).hasSize(4);
    }

    @ParameterizedTest
    @CsvSource({
        "422, insufficient-funds,     true",
        "404, unknown-account,        true",
        "422, idempotency-key-reused, true",
        "409, posting-contention,     false",
        "409, idempotency-key-in-use, false",
        "500, insufficient-funds,     false",
        "503, unknown-account,        false",
        // About our access and not about the posting.
        "401, unauthenticated,        false",
        "403, forbidden,              false",
        "429, too-many-requests,      false"
    })
    void aRefusalIsFinalUnlessItSaysTryAgain(int status, String problem, boolean isFinal) {
        var _ = ledger.post(payout());
        server.behave(_ -> problem(status, problem));

        if (isFinal) {
            assertThatThrownBy(() -> ledger.post(payout()))
                    .isInstanceOf(Ledger.Refused.class)
                    .hasMessage(problem + ": why");
        } else {
            assertThatThrownBy(() -> ledger.post(payout())).isInstanceOf(Unavailable.class);
        }
    }

    // --- payment-service ---

    @ParameterizedTest
    @CsvSource({
        "COMPLETED,     COMPLETED",
        "FAILED,        FAILED",
        "COMPENSATED,   FAILED",
        "PSP_UNKNOWN,   UNKNOWN",
        "PSP_SUBMITTED, IN_PROGRESS",
        "SOMETHING_NEW, IN_PROGRESS"
    })
    void aPaymentsStateIsWhatItMeansForTheBooks(String state, Status expected) {
        server.behave(_ -> Reply.of(200, """
                {"id":"%s","status":"%s","ledgerTransactionId":null}""".formatted(ID, state)));

        assertThat(payments.find(TENANT, ID)).hasValueSatisfying(found -> {
            assertThat(found.status()).isEqualTo(expected);
            assertThat(found.transactionId()).isNull();
        });
    }

    @Test
    void anUnknownPaymentIsAnAnswer() {
        server.behave(_ -> problem(404, "unknown-payment"));

        assertThat(payments.find(TENANT, ID)).isEmpty();
        assertThat(payments.notYet(TENANT, ID)).isEmpty();
        assertThat(payments.settled(TENANT, ID, "PSP-1", Money.of(5, "INR"))).isEmpty();
        assertThat(server.requests.getLast().body())
                .isEqualTo("{\"finding\":\"SETTLED\",\"pspRef\":\"PSP-1\",\"amount\":5,\"currency\":\"INR\"}");
        assertThat(server.requests.get(1).body()).isEqualTo("{\"finding\":\"NOT_YET\"}");
    }

    // --- the PSP ---

    @Test
    void downloadsAFile() throws Exception {
        server.behave(_ -> Reply.of(200, "header\n#END 0\n"));
        Path file = directory.resolve("file.csv");

        psp.download(TENANT, DAY, file);

        assertThat(file).hasContent("header\n#END 0\n");
        assertThat(server.requests.getFirst().path()).isEqualTo("/psp/settlements/2026-11-02/" + TENANT);
    }

    /** 599 isn't in the standard, but some proxies answer with it. */
    @ParameterizedTest
    @CsvSource({"404, no settlement file for 2026-11-02 yet", "500, 500", "599, 599", "302, 302"})
    void saysWhyThereIsNoFile(int status, String reason) {
        server.behave(_ -> Reply.of(status, "oops"));
        Path file = directory.resolve("file.csv");

        assertThatThrownBy(() -> psp.download(TENANT, DAY, file))
                .isInstanceOf(Unavailable.class)
                .hasMessageContaining(reason);

        assertThat(file).doesNotExist();
    }

    // --- everybody ---

    @Test
    void whateverIsNoAnswerMeansTryAgain() {
        List<ThrowingCallable> calls = List.of(
                () -> ledger.recorded(TENANT, DAY, null, 10),
                () -> ledger.withReference(TENANT, "r"),
                () -> ledger.accountType(TENANT, ID),
                () -> ledger.post(payout()),
                () -> payments.find(TENANT, ID),
                () -> payments.withPspRef(TENANT, "PSP-1"),
                () -> payments.never(TENANT, ID),
                () -> payments.unresolved(TENANT, null, 10),
                () -> psp.accounts(DAY),
                () -> psp.download(TENANT, DAY, directory.resolve("slow")));
        List<Reply> replies = List.of(
                Reply.of(404, "{\"error\":\"no such page\"}"),
                Reply.of(500, "{}"),
                Reply.of(200, "").after(Duration.ofSeconds(2)));

        for (Reply reply : replies) {
            server.behave(_ -> reply);
            assertThat(calls).allSatisfy(call -> assertThatThrownBy(call).isInstanceOf(Unavailable.class));
        }
        server.behave(_ -> Reply.of(200, "not json"));
        assertThat(calls.subList(0, 9))
                .allSatisfy(call -> assertThatThrownBy(call).isInstanceOf(Unavailable.class));
        server.close();
        assertThat(calls).allSatisfy(call -> assertThatThrownBy(call).isInstanceOf(Unavailable.class));
        assertThat(Files.exists(directory.resolve("slow"))).isFalse();
    }

    private static Reply problem(int status, String code) {
        return Reply.of(status, """
                {"type":"urn:ledgerline:problem:%s","title":"t","status":%d,"detail":"why"}""".formatted(code, status));
    }

    private static Posting payout() {
        return Posting.settlement(UUID.randomUUID(), TENANT, DAY, Money.of(1_000, "INR"));
    }

    /** Only our own accounts are looked up. */
    @Test
    void anAccountThatIsNamedNeedsNoLookup() {
        Money amount = Money.of(5, "INR");
        Posting posting = new Posting(
                UUID.randomUUID(),
                TENANT,
                DAY,
                Posting.Purpose.RESOLUTION,
                "resolve-1",
                UUID.randomUUID(),
                List.of(
                        new Posting.Entry(new AccountRef.ById(UUID.randomUUID()), Side.DEBIT, amount),
                        new Posting.Entry(new AccountRef.ById(UUID.randomUUID()), Side.CREDIT, amount)));

        var _ = ledger.post(posting);

        assertThat(server.requests).hasSize(1);
    }
}
