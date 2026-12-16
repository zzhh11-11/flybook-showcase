package com.flight.config;

import com.zaxxer.hikari.HikariDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

import javax.sql.DataSource;

import java.sql.Connection;
import java.util.Map;

/**
 * Read-Write Splitting using Spring's AbstractRoutingDataSource.
 * <p>
 * Zero additional dependencies — uses HikariCP pools for both
 * write (primary) and read (replica) with automatic fallback.
 * <p>
 * <b>Prod:</b> Two HikariCP pools with read-write routing.
 * <b>Dev:</b> Single DataSource from spring.datasource.* (unchanged).
 */
@Slf4j
@Configuration
@Profile("prod")
public class ReadWriteDataSourceConfig {

    private static final int CONNECTION_VALIDATION_TIMEOUT_SECONDS = 3;

    @Bean
    @ConfigurationProperties("spring.datasource.write")
    public DataSourceProperties writeDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    @ConfigurationProperties("spring.datasource.read")
    public DataSourceProperties readDataSourceProperties() {
        return new DataSourceProperties();
    }

    @Bean
    public DataSource writeDataSource(@Qualifier("writeDataSourceProperties") DataSourceProperties props) {
        return props.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean
    public DataSource readDataSource(@Qualifier("readDataSourceProperties") DataSourceProperties props) {
        return props.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean
    @Primary
    public DataSource routingDataSource(
            @Qualifier("writeDataSource") DataSource writeDs,
            @Qualifier("readDataSource") DataSource readDs) {
        var router = new AbstractRoutingDataSource() {
            @Override
            protected Object determineCurrentLookupKey() {
                // ReadOnlyInterceptor (flight-infra) sets the shared ReadWriteContext flag.
                // Map that boolean to the lookup keys registered below.
                return ReadWriteContext.isReadOnly() ? "read" : "write";
            }
        };
        router.setDefaultTargetDataSource(writeDs);
        router.setTargetDataSources(Map.of(
                "write", writeDs,
                "read", readDs
        ));
        router.afterPropertiesSet();
        log.info("Read-write DataSource configured with shared ReadWriteContext");
        return router;
    }

    @Bean
    public HealthIndicator readWriteHealthIndicator(DataSource dataSource) {
        return () -> {
            try (Connection conn = dataSource.getConnection()) {
                return conn.isValid(CONNECTION_VALIDATION_TIMEOUT_SECONDS)
                        ? Health.up().withDetail("mode", "readwrite-splitting").build()
                        : Health.down().withDetail("reason", "validation failed").build();
            } catch (Exception e) {
                return Health.down(e).build();
            }
        };
    }
}
