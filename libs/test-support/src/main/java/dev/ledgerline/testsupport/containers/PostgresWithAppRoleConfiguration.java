package dev.ledgerline.testsupport.containers;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A real Postgres with the same three roles as production (ADR-0029): Flyway migrates as the
 * container's superuser (the owner), the application connects as {@value #APP_ROLE}, and its jobs
 * that work across tenants as {@value #JOBS_ROLE}. The last two only have the privileges the
 * migrations grant them.
 *
 * <p>Import it next to {@code @SpringBootTest}. The service's Flyway placeholders {@code app_role}
 * and {@code jobs_role} are pointed at the test roles.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresWithAppRoleConfiguration {

    public static final String APP_ROLE = "app_user";
    public static final String APP_PASSWORD = "app_password";
    public static final String JOBS_ROLE = "jobs_user";
    public static final String JOBS_PASSWORD = "jobs_password";

    @Bean
    public PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer(ContainerImages.POSTGRES).withInitScript("testcontainers/create-app-role.sql");
    }

    @Bean
    public DynamicPropertyRegistrar postgresProperties(PostgreSQLContainer postgres) {
        return registry -> {
            registry.add("spring.datasource.url", postgres::getJdbcUrl);
            registry.add("spring.datasource.username", () -> APP_ROLE);
            registry.add("spring.datasource.password", () -> APP_PASSWORD);
            registry.add("tenancy.every-tenant.username", () -> JOBS_ROLE);
            registry.add("tenancy.every-tenant.password", () -> JOBS_PASSWORD);
            registry.add("spring.flyway.url", postgres::getJdbcUrl);
            registry.add("spring.flyway.user", postgres::getUsername);
            registry.add("spring.flyway.password", postgres::getPassword);
            registry.add("spring.flyway.placeholders.app_role", () -> APP_ROLE);
            registry.add("spring.flyway.placeholders.jobs_role", () -> JOBS_ROLE);
        };
    }

    /** Not a default candidate: only an injection point marked {@link DatabaseOwner} gets it. */
    @Bean(defaultCandidate = false)
    @DatabaseOwner
    public JdbcTemplate ownerJdbcTemplate(PostgreSQLContainer postgres) {
        return new JdbcTemplate(
                new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword()));
    }
}
