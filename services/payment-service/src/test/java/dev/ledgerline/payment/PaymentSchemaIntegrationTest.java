package dev.ledgerline.payment;

import static dev.ledgerline.payment.Shop.id;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.payment.domain.PaymentState;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/** The database keeps the saga's rules even if the code has a bug (invariant I14). */
@PaymentIntegrationTest
class PaymentSchemaIntegrationTest {

    @Autowired
    private FakeLedger ledger;

    @Autowired
    private FakePsp psp;

    @Autowired
    private CircuitBreakerRegistry breakers;

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @LocalServerPort
    private int port;

    private Shop shop;

    @BeforeEach
    void open() {
        psp.behave();
        ledger.clearFault();
        shop = new Shop(ledger, port);
    }

    @AfterEach
    void behaveAgain() {
        breakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    @Test
    void codeAndDatabaseHaveTheSameTransitions() {
        List<String> inCode = Arrays.stream(PaymentState.values())
                .flatMap(from -> from.next().stream().map(to -> from + " " + to))
                .toList();

        assertThat(jdbc.queryForList("SELECT from_state || ' ' || to_state FROM payment_state_rule", String.class))
                .containsExactlyInAnyOrderElementsOf(inCode);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "UPDATE payment SET state = 'INITIATED', hold_id = NULL WHERE id = ?",
                "UPDATE payment SET state = 'COMPLETED', transaction_id = id WHERE id = ?",
                "UPDATE payment SET state = 'FAILED', failure_code = 'X', next_attempt_at = NULL WHERE id = ?",
                "UPDATE payment SET hold_id = NULL WHERE id = ?",
                "UPDATE payment SET state = 'COMPENSATING' WHERE id = ?",
                "UPDATE payment SET state = 'PSP_SUBMITTED' WHERE id = ?",
                "UPDATE payment SET amount = amount + 1 WHERE id = ?",
                "UPDATE payment SET payee_account = payer_account WHERE id = ?",
                "UPDATE payment SET tenant_id = id WHERE id = ?",
                "DELETE FROM payment WHERE id = ?",
                "UPDATE payment_transition SET cause = 'nothing happened' WHERE payment_id = ?",
                "DELETE FROM payment_transition WHERE payment_id = ?"
            })
    void refusesToBreakTheRules(String sql) {
        UUID payment = waiting();

        assertThatThrownBy(() -> jdbc.update(sql, payment)).isInstanceOf(DataAccessException.class);

        assertThat(shop.path(payment)).containsExactly("INITIATED", "FUNDS_HELD", "PENDING_PSP");
    }

    @Test
    void recordsATransitionNobodyWroteDown() {
        UUID payment = waiting();

        jdbc.update(
                "UPDATE payment SET state = 'COMPENSATING', cause = 'by hand', failure_code = 'X', next_attempt_at = NULL"
                        + " WHERE id = ?",
                payment);

        assertThat(shop.path(payment)).endsWith("PENDING_PSP", "COMPENSATING");
    }

    /** A payment that rests in PENDING_PSP with funds held. */
    private UUID waiting() {
        breakers.circuitBreaker("psp-submit").transitionToForcedOpenState();
        UUID payment = id(shop.pay("P2P", shop.alice, shop.bob, 1_000));
        shop.awaitStatus(payment, "PENDING_PSP");
        return payment;
    }
}
