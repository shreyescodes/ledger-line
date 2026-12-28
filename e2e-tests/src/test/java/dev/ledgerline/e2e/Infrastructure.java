package dev.ledgerline.e2e;

import dev.ledgerline.testsupport.containers.ContainerImages;
import dev.ledgerline.testsupport.containers.KafkaContainerConfiguration;
import dev.ledgerline.testsupport.token.TokenIssuer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/** One Postgres with a database per service, set up like the local stack, and one Kafka broker. */
final class Infrastructure implements AutoCloseable {

    private static final String PASSWORD = "e2e-only";

    private final Path logs;
    private final PostgreSQLContainer postgres = new PostgreSQLContainer(ContainerImages.POSTGRES)
            .withDatabaseName("postgres")
            .withUsername("postgres")
            .withEnv("SERVICE_DB_PASSWORD", PASSWORD)
            .withEnv("APP_DB_PASSWORD", PASSWORD)
            .withEnv("JOBS_DB_PASSWORD", PASSWORD)
            .withCopyFileToContainer(
                    MountableFile.forHostPath(System.getProperty("e2e.databases"), 0755),
                    "/docker-entrypoint-initdb.d/01-service-databases.sh");
    private final KafkaContainer kafka = KafkaContainerConfiguration.create();

    /**
     * Starts nothing yet.
     *
     * @param test keeps the logs of its services apart from those of other tests
     */
    Infrastructure(Class<?> test) {
        this.logs = Path.of(System.getProperty("e2e.logs"), test.getSimpleName());
    }

    void start() {
        Startables.deepStart(postgres, kafka).join();
    }

    /** A service that needs nothing of this, not started yet. */
    ServiceProcess service(String name) throws IOException {
        return new ServiceProcess(name, logs, Map.of());
    }

    /** A service with its own database, not started yet. */
    ServiceProcess service(String name, String database) throws IOException {
        ServiceProcess service = service(name);
        TokenIssuer.shared().properties().forEach(service::with);
        return service.with("spring.datasource.url", url(database))
                .with("spring.datasource.password", PASSWORD)
                .with("spring.flyway.password", PASSWORD)
                .with("tenancy.every-tenant.password", PASSWORD)
                .with("spring.kafka.bootstrap-servers", kafka());
    }

    String kafka() {
        return kafka.getBootstrapServers();
    }

    /** Direct access, as the database's superuser. */
    JdbcTemplate database(String name) {
        return new JdbcTemplate(new DriverManagerDataSource(url(name), postgres.getUsername(), postgres.getPassword()));
    }

    private String url(String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(postgres.getHost(), postgres.getMappedPort(5432), database);
    }

    @Override
    public void close() {
        kafka.stop();
        postgres.stop();
    }
}
