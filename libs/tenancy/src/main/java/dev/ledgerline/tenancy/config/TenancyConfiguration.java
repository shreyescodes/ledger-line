package dev.ledgerline.tenancy.config;

import com.zaxxer.hikari.HikariDataSource;
import dev.ledgerline.tenancy.EveryTenant;
import dev.ledgerline.tenancy.TenantDataSource;
import dev.ledgerline.tenancy.TenantIsolationCheck;
import io.micrometer.core.instrument.MeterRegistry;
import javax.sql.DataSource;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * For services with a database: {@code @Import} it, enable row-level security in the migrations, and
 * bind a {@link dev.ledgerline.common.tenant.TenantScope} wherever work comes in.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TenancyProperties.class)
public class TenancyConfiguration {

    /** Wraps Spring Boot's own pool instead of replacing it, so its settings and metrics keep working. */
    @Bean
    static BeanPostProcessor tenantDataSources() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                return bean instanceof DataSource dataSource && !(bean instanceof TenantDataSource)
                        ? new TenantDataSource(dataSource)
                        : bean;
            }
        };
    }

    /**
     * The pool isn't a {@link DataSource} bean, so nothing can get it by accident: whoever wants to
     * work across tenants has to ask for {@link EveryTenant}.
     */
    @Bean
    EveryTenantPool everyTenantPool(
            JdbcConnectionDetails database, TenancyProperties properties, ObjectProvider<MeterRegistry> meters) {
        HikariDataSource pool = new HikariDataSource();
        pool.setPoolName("every-tenant");
        pool.setJdbcUrl(database.getJdbcUrl());
        pool.setUsername(properties.everyTenant().username());
        pool.setPassword(properties.everyTenant().password());
        pool.setMaximumPoolSize(properties.everyTenant().poolSize());
        pool.setMinimumIdle(1);
        meters.ifUnique(pool::setMetricRegistry);
        return new EveryTenantPool(pool);
    }

    @Bean
    EveryTenant everyTenant(EveryTenantPool pool) {
        return new EveryTenant(pool.dataSource());
    }

    @Bean
    TenantIsolationCheck tenantIsolationCheck(DataSource dataSource, EveryTenant everyTenant) {
        return new TenantIsolationCheck(dataSource, everyTenant);
    }

    /** Closes the pool when the service stops. */
    record EveryTenantPool(HikariDataSource dataSource) implements DisposableBean {
        @Override
        public void destroy() {
            dataSource.close();
        }
    }
}
