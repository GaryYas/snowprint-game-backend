package com.snowprint.game.cache;

import java.time.Clock;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.snowprint.game.common.GameDay;
import com.snowprint.game.external.ExternalModels.GameConfig;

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

    /** Upserts the snapshot; an unchanged config writes nothing (checked by the database itself). */
    public void save(GameConfig config) {
        jdbc.sql("""
                INSERT INTO config_snapshot (id, payload, fetched_at) VALUES (1, :payload, :now)
                ON CONFLICT (id) DO UPDATE SET payload = EXCLUDED.payload, fetched_at = EXCLUDED.fetched_at
                WHERE config_snapshot.payload IS DISTINCT FROM EXCLUDED.payload
                """)
                .param("payload", write(config))
                .param("now", GameDay.utc(clock.instant()))
                .update();
    }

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
