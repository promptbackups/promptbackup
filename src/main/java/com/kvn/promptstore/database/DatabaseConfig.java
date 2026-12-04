package com.kvn.promptstore.database;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Startup that survives an unreachable database: status bean, retrying migration strategy, health indicator. */
@Configuration(proxyBeanMethods = false)
class DatabaseConfig {

    @Bean
    DatabaseStatus databaseStatus(@Value("${promptstore.db.retry-seconds:15}") long retrySeconds) {
        return new DatabaseStatus(Duration.ofSeconds(retrySeconds));
    }

    @Bean
    FlywayMigrationStrategy retryingMigration(DatabaseStatus status) {
        return flyway -> new DatabaseStarter(flyway::migrate, status, status.retryInterval()).start();
    }

    /** DOWN (HTTP 503 on /actuator/health) until the database has been reached and migrated. */
    @Bean
    HealthIndicator migrationsHealthIndicator(DatabaseStatus status) {
        return () -> status.ready() ? Health.up().build()
                : Health.down().withDetail("reason", status.describe()).build();
    }
}
