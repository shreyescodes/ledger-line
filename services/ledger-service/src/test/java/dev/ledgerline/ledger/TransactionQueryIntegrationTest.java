package dev.ledgerline.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import dev.ledgerline.common.money.Money;
import dev.ledgerline.common.tenant.TenantScope;
import dev.ledgerline.ledger.application.LedgerService;
import dev.ledgerline.ledger.application.RecordedTransaction;
import dev.ledgerline.ledger.application.RecordedTransaction.Entry;
import dev.ledgerline.ledger.application.TransactionPage;
import dev.ledgerline.ledger.application.TransactionQuery;
import dev.ledgerline.ledger.domain.Account;
import dev.ledgerline.ledger.domain.AccountType;
import dev.ledgerline.ledger.domain.Side;
import dev.ledgerline.ledger.domain.TenantId;
import dev.ledgerline.ledger.domain.TransactionId;
import dev.ledgerline.testsupport.tenant.Unscoped;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

/** Finding transactions by period and by reference, which reconciliation relies on to see everything. */
@LedgerIntegrationTest
class TransactionQueryIntegrationTest {

    @Autowired
    private LedgerService ledger;

    @Autowired
    private TransactionQuery query;

    @LocalServerPort
    private int port;

    private Books books;
    private Account alice;

    @BeforeEach
    void openBooks() {
        books = new Books(ledger);
        alice = books.open(AccountType.CUSTOMER_WALLET, "INR");
    }

    @Test
    void pagesThroughAPeriodWithoutLosingOrRepeatingAnything() {
        for (int amount = 1; amount <= 7; amount++) {
            books.fund(alice, amount);
        }

        List<Long> amounts = new ArrayList<>();
        List<Integer> pageSizes = new ArrayList<>();
        Optional<TransactionId> cursor = Optional.empty();
        do {
            TransactionPage page = query.recorded(books.tenant, Instant.EPOCH, tomorrow(), cursor.orElse(null), 3);
            pageSizes.add(page.transactions().size());
            page.transactions()
                    .forEach(
                            one -> amounts.add(one.entries().getFirst().amount().amount()));
            cursor = page.nextCursor();
        } while (cursor.isPresent());

        assertThat(amounts).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L);
        assertThat(pageSizes).as("the limit counts transactions, not entries").containsExactly(3, 3, 1);
    }

    @Test
    void anExactlyFullPageIsTheLastOne() {
        books.fund(alice, 1);
        books.fund(alice, 2);

        TransactionPage page = query.recorded(books.tenant, Instant.EPOCH, tomorrow(), null, 2);

        assertThat(page.transactions()).hasSize(2);
        assertThat(page.nextCursor()).isEmpty();
    }

    @Test
    void aPeriodIncludesItsStartAndNotItsEnd() {
        books.fund(alice, 100);
        Instant recordedAt = all().getFirst().recordedAt();

        assertThat(query.recorded(books.tenant, recordedAt, recordedAt.plusMillis(1), null, 10)
                        .transactions())
                .hasSize(1);
        assertThat(query.recorded(books.tenant, recordedAt.minusMillis(1), recordedAt, null, 10)
                        .transactions())
                .as("so two days that follow each other never both have it")
                .isEmpty();
    }

    @Test
    void tellsWhatKindOfAccountEachEntryIsOn() {
        books.fund(alice, 100);

        assertThat(all().getFirst().entries())
                .extracting(Entry::accountType, Entry::side, Entry::amount)
                .containsExactlyInAnyOrder(
                        tuple(AccountType.PSP_CLEARING, Side.DEBIT, Money.of(100, "INR")),
                        tuple(AccountType.CUSTOMER_WALLET, Side.CREDIT, Money.of(100, "INR")));
    }

    @Test
    void findsTransactionsByReference() {
        Account bob = books.open(AccountType.CUSTOMER_WALLET, "INR");
        books.fund(alice, 100);
        String reference = "pay-" + UUID.randomUUID();
        ledger.transfer(books.tenant, alice.id(), bob.id(), Money.of(40, "INR"), reference);

        assertThat(query.withReference(books.tenant, reference))
                .singleElement()
                .extracting(RecordedTransaction::reference)
                .isEqualTo(reference);
        assertThat(query.withReference(books.tenant, "something-else")).isEmpty();
        assertThat(forAnotherTenant(other -> query.withReference(other, reference)))
                .as("another tenant")
                .isEmpty();
    }

    @Test
    void anotherTenantFindsNothing() {
        books.fund(alice, 100);

        assertThat(forAnotherTenant(other -> query.recorded(other, Instant.EPOCH, tomorrow(), null, 10)
                        .transactions()))
                .isEmpty();
    }

    /** An empty page would look like the end of the day, and reconciliation would miss the rest. */
    @Test
    void anUnknownCursorIsAnErrorAndNotTheEnd() {
        books.fund(alice, 100);

        assertThatThrownBy(() -> query.recorded(
                        books.tenant, Instant.EPOCH, tomorrow(), new TransactionId(UUID.randomUUID()), 10))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void worksOverHttp() {
        books.fund(alice, 100);
        books.fund(alice, 200);
        RestClient http = RestClient.builder()
                .baseUrl("http://localhost:" + port)
                .defaultHeader("Authorization", LedgerTokens.of(books.tenant.value()))
                .defaultStatusHandler(HttpStatusCode::isError, (_, _) -> {})
                .build();
        String period = "/v1/transactions?recordedFrom=2020-01-01T00:00:00Z&recordedBefore=" + tomorrow();

        JsonNode first = http.get().uri(period + "&limit=1").retrieve().body(JsonNode.class);
        JsonNode second = http.get()
                .uri(period + "&limit=1&after=" + first.get("nextCursor").asString())
                .retrieve()
                .body(JsonNode.class);

        assertThat(first.get("items").get(0).get("type").asString()).isEqualTo("TOP_UP");
        assertThat(first.get("items").get(0).get("entries").get(0).get("amount").asLong())
                .isEqualTo(100);
        assertThat(second.get("items")
                        .get(0)
                        .get("entries")
                        .get(0)
                        .get("amount")
                        .asLong())
                .isEqualTo(200);
        assertThat(second.get("nextCursor").isNull()).isTrue();
        assertThat(http.get()
                        .uri("/v1/transactions?reference=fund")
                        .retrieve()
                        .body(JsonNode.class)
                        .get("items"))
                .hasSize(2);
        assertThat(http.get()
                        .uri(period + "&after=" + UUID.randomUUID())
                        .retrieve()
                        .toBodilessEntity()
                        .getStatusCode()
                        .value())
                .isEqualTo(422);
    }

    private static List<RecordedTransaction> forAnotherTenant(Function<TenantId, List<RecordedTransaction>> work) {
        UUID other = UUID.randomUUID();
        return Unscoped.call(() -> TenantScope.call(other, () -> work.apply(new TenantId(other))));
    }

    private List<RecordedTransaction> all() {
        return query.recorded(books.tenant, Instant.EPOCH, tomorrow(), null, 100)
                .transactions();
    }

    private static Instant tomorrow() {
        return Instant.now().plus(Duration.ofDays(1));
    }
}
