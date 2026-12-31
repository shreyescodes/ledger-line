package dev.ledgerline.payment;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ledgerline.testsupport.actuator.ActuatorContractTest;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Starts the service against a real Postgres in Docker, then checks Flyway and the endpoints. */
@PaymentIntegrationTest
class PaymentServiceIntegrationTest extends ActuatorContractTest {

    @Autowired
    @DatabaseOwner
    private JdbcTemplate jdbc;

    @Override
    protected Set<String> readinessComponents() {
        return Set.of("readinessState", "db");
    }

    @Test
    void flywayAppliedEveryMigration() {
        assertThat(jdbc.queryForList(
                        "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                        String.class))
                .containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14");
    }
}
