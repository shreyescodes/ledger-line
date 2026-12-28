package dev.ledgerline.messaging.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ledgerline.messaging.MessagingIntegrationTest;
import dev.ledgerline.messaging.outbox.OutboxRelay;
import dev.ledgerline.testsupport.containers.DatabaseOwner;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Objects;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.transaction.PlatformTransactionManager;

@MessagingIntegrationTest
class OutboxJobsIntegrationTest {

    @Autowired
    @DatabaseOwner
    private JdbcTemplate owner;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private KafkaAdmin admin;

    @Test
    void theLagIsUnknownWhileTheDatabaseIsDown() {
        owner.execute("TRUNCATE outbox");
        Database database = new Database(Objects.requireNonNull(owner.getDataSource()));
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        OutboxProperties properties =
                new OutboxProperties(true, Duration.ofMillis(200), 500, Duration.ofSeconds(30), Duration.ofDays(7));
        OutboxRelay relay = new OutboxRelay(
                JdbcClient.create(database),
                transactionManager,
                _ -> {
                    throw new IllegalStateException("nothing is published here");
                },
                Clock.systemUTC(),
                properties.batchSize(),
                properties.sendTimeout(),
                meters);
        OutboxJobs jobs = new OutboxJobs(relay, admin, Clock.systemUTC(), properties, meters);
        assertThat(lag(meters)).as("not measured yet").isNaN();

        jobs.measureLag();
        assertThat(lag(meters)).isZero();

        database.down = true;
        assertThatThrownBy(jobs::measureLag).isInstanceOf(DataAccessException.class);
        assertThat(lag(meters)).as("0 would look healthy").isNaN();
    }

    private static double lag(SimpleMeterRegistry meters) {
        return meters.get("outbox.lag").gauge().value();
    }

    private static final class Database extends DelegatingDataSource {

        private boolean down;

        Database(DataSource database) {
            super(database);
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (down) {
                throw new SQLException("the database is down");
            }
            return super.getConnection();
        }
    }
}
