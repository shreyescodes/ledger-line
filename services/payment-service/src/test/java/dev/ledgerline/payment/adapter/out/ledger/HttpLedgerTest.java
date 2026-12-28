package dev.ledgerline.payment.adapter.out.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.common.idempotency.IdempotencyKey;
import dev.ledgerline.common.money.CurrencyCode;
import dev.ledgerline.common.money.Money;
import dev.ledgerline.payment.HttpStub;
import dev.ledgerline.payment.HttpStub.Reply;
import dev.ledgerline.payment.application.Ledger;
import dev.ledgerline.payment.domain.SystemAccount;
import dev.ledgerline.payment.domain.TenantId;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.RestClient;

/** Which answers of the ledger are final. Its real API is covered by the end-to-end tests. */
class HttpLedgerTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID HOLD = UUID.randomUUID();

    private final HttpStub server = new HttpStub(_ -> Reply.of(201, "{\"id\":\"%s\"}".formatted(HOLD)));
    private final Ledger ledger =
            new HttpLedger(RestClient.builder().baseUrl(server.url().toString()).build());

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void sendsTheKeyOfTheStep() {
        assertThat(hold()).isEqualTo(HOLD);

        assertThat(server.requests).singleElement().satisfies(request -> {
            assertThat(request.path()).isEqualTo("/v1/holds");
            assertThat(request.key()).isEqualTo("payment:1:hold");
            assertThat(request.body()).doesNotContain("expires");
        });
    }

    @ParameterizedTest
    @CsvSource({
        "422, insufficient-funds,     true",
        "404, unknown-account,        true",
        "409, hold-not-active,        true",
        "422, idempotency-key-reused, true",
        "409, posting-contention,     false",
        "409, idempotency-key-in-use, false",
        "500, insufficient-funds,     false",
        // About our access and not about the payment, which must survive a wrong setting.
        "401, unauthenticated,        false",
        "403, forbidden,              false",
        "429, too-many-requests,      false"
    })
    void aRefusalIsFinalUnlessItSaysTryAgain(int status, String problem, boolean isFinal) {
        server.behave(_ -> Reply.of(status, """
                {"type":"urn:ledgerline:problem:%s","title":"t","status":%d,"detail":"why"}""".formatted(problem, status)));

        if (isFinal) {
            assertThatThrownBy(this::hold)
                    .isInstanceOfSatisfying(
                            Ledger.Refused.class, e -> assertThat(e.code()).isEqualTo(problem));
        } else {
            assertThatThrownBy(this::hold).isInstanceOf(Ledger.Unavailable.class);
        }
    }

    @Test
    void anythingItDoesNotUnderstandIsNoRefusal() {
        server.behave(_ -> Reply.of(404, "{\"error\":\"no such page\"}"));
        assertThatThrownBy(this::hold).isInstanceOf(Ledger.Unavailable.class);

        server.behave(_ -> Reply.of(201, "not json"));
        assertThatThrownBy(this::hold).isInstanceOf(Ledger.Unavailable.class);

        server.close();
        assertThatThrownBy(this::hold).isInstanceOf(Ledger.Unavailable.class);
    }

    @Test
    void asksForASystemAccountOnlyOnce() {
        CurrencyCode inr = CurrencyCode.of("INR");
        UUID first = ledger.systemAccount(TENANT, SystemAccount.PSP_CLEARING, inr);

        assertThat(ledger.systemAccount(TENANT, SystemAccount.PSP_CLEARING, inr))
                .isEqualTo(first);
        assertThat(server.requests).hasSize(1);

        ledger.systemAccount(TENANT, SystemAccount.PSP_CLEARING, CurrencyCode.of("USD"));
        ledger.systemAccount(new TenantId(UUID.randomUUID()), SystemAccount.PSP_CLEARING, inr);
        assertThat(server.requests).hasSize(3);
    }

    private UUID hold() {
        return ledger.hold(TENANT, new IdempotencyKey("payment:1:hold"), ACCOUNT, Money.of(100, "INR"), "1");
    }
}
