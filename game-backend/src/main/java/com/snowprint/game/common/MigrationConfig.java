package com.snowprint.game.common;

import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Database migrations run on a connection of their own, not one from the request pool. The pool
 * sets {@code statement_timeout} to 2 s, which would cancel a long migration (an index on a large
 * table, a backfill) and stop the instance from starting. A separate connection also keeps the
 * migration's session settings out of the pool.
 */
@Configuration
class MigrationConfig {

    /**
     * Same database and credentials as the pool, without its statement timeout. A migration waits
     * at most 5 s for a lock instead: one queued behind live traffic would otherwise block every
     * query that queues behind it.
     *
     * @param database the database the application connects to
     * @return the customizer applied to Flyway
     */
    @Bean
    FlywayConfigurationCustomizer migrationConnection(JdbcConnectionDetails database) {
        return flyway -> flyway
                .dataSource(database.getJdbcUrl(), database.getUsername(), database.getPassword())
                .initSql("SET lock_timeout = '5s'");
    }
}
