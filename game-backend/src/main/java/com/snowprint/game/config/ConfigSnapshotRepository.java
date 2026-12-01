package com.snowprint.game.config;

import java.time.Clock;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.snowprint.game.common.GameDay;
import com.snowprint.game.config.GameConfig;

/** The last config successfully loaded from the Config service, kept in Postgres. */
@Repository
public class ConfigSnapshotRepository {

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    ConfigSnapshotRepository(JdbcClient jdbc, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /**
     * Saves the config as the snapshot; an unchanged config writes nothing (checked by the database
     * itself).
     *
     * @param config the config just loaded from the Config service
     */
    public void save(GameConfig config) {
        jdbc.sql("""
                INSERT INTO config_snapshot (id, payload, fetched_at) VALUES (1, :payload, :now)
                ON CONFLICT (id) DO UPDATE SET payload = EXCLUDED.payload, fetched_at = EXCLUDED.fetched_at
                WHERE config_snapshot.payload IS DISTINCT FROM EXCLUDED.payload
                """)
                .param("payload", write(config))
                .param("now", GameDay.toTimestamp(clock.instant()))
                .update();
    }

    /**
     * Loads the snapshot.
     *
     * @return the last config saved, or empty if none was ever saved
     */
    public Optional<GameConfig> load() {
        return jdbc.sql("SELECT payload FROM config_snapshot WHERE id = 1")
                .query(String.class)
                .optional()
                .map(this::read);
    }

    private String write(GameConfig config) {
        try {
            return json.writeValueAsString(config);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private GameConfig read(String payload) {
        try {
            return json.readValue(payload, GameConfig.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
