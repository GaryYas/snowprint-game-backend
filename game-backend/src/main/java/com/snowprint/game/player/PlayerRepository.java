package com.snowprint.game.player;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.snowprint.game.common.GameDay;
import com.snowprint.game.common.GameProperties;

/** Player rows and the per-level daily start counts. */
@Repository
public class PlayerRepository {

    private final JdbcClient jdbc;
    private final Duration lastActiveThrottle;

    PlayerRepository(JdbcClient jdbc, GameProperties properties) {
        this.jdbc = jdbc;
        this.lastActiveThrottle = properties.player().lastActiveThrottle();
    }

    /**
     * Creates the player on first contact; otherwise moves lastActive forward.
     * <p>
     * lastActive is only written if the stored value is older than the throttle, so most requests
     * write nothing. One statement, so two first requests in parallel can't both create the player.
     *
     * @param playerId the player
     * @param now      the current time
     */
    public void createOrTouch(String playerId, Instant now) {
        jdbc.sql("""
                INSERT INTO player (id, created_at, last_active) VALUES (:id, :now, :now)
                ON CONFLICT (id) DO UPDATE SET last_active = EXCLUDED.last_active
                WHERE player.last_active < :threshold
                """)
                .param("id", playerId)
                .param("now", GameDay.toTimestamp(now))
                .param("threshold", GameDay.toTimestamp(now.minus(lastActiveThrottle)))
                .update();
    }

    /**
     * Returns when the player was last active.
     *
     * @param playerId an existing player
     * @return the stored lastActive (at most the throttle behind the latest request)
     */
    public Instant findLastActive(String playerId) {
        return jdbc.sql("SELECT last_active FROM player WHERE id = :id")
                .param("id", playerId)
                .query((rs, n) -> rs.getObject("last_active", OffsetDateTime.class).toInstant())
                .single();
    }

    /**
     * Returns how many battles the player started per level on a day.
     *
     * @param playerId the player
     * @param day      the game day
     * @return levelId → number of starts; levels without starts are absent
     */
    public Map<Integer, Integer> findStartCounts(String playerId, LocalDate day) {
        Map<Integer, Integer> counts = new HashMap<>();
        jdbc.sql("SELECT level_id, count FROM daily_level_starts WHERE player_id = :id AND day = :day")
                .param("id", playerId)
                .param("day", day)
                .query(rs -> {
                    counts.put(rs.getInt("level_id"), rs.getInt("count"));
                });
        return counts;
    }
}
