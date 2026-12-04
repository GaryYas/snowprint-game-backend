package com.snowprint.game;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Migrations must not run under the request pool's 2 s statement timeout. */
class MigrationConnectionIT extends IntegrationTest {

    @Autowired
    Flyway flyway;

    @Autowired
    DataSource pool;

    @Test
    void migrationsRunWithoutThePoolStatementTimeoutButWithALockTimeout() throws SQLException {
        DataSource migrations = flyway.getConfiguration().getDataSource();
        assertThat(migrations).isNotSameAs(pool);

        try (Connection connection = migrations.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(flyway.getConfiguration().getInitSql());
            assertThat(setting(statement, "statement_timeout")).isEqualTo("0");
            assertThat(setting(statement, "lock_timeout")).isEqualTo("5s");
        }
        try (Connection connection = pool.getConnection(); Statement statement = connection.createStatement()) {
            assertThat(setting(statement, "statement_timeout")).isEqualTo("2s");
        }
    }

    private static String setting(Statement statement, String name) throws SQLException {
        try (ResultSet result = statement.executeQuery("SHOW " + name)) {
            result.next();
            return result.getString(1);
        }
    }
}
