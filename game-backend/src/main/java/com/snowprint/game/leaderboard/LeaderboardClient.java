package com.snowprint.game.leaderboard;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import com.snowprint.game.common.GameProperties;
import com.snowprint.game.external.ResilientCaller;

/**
 * Leaderboard Service. Every call carries the game {@code day}; updates also carry a
 * {@code version} so that the Leaderboard ignores updates older than what it already has
 * (documented API extension, see README).
 */
@Component
public class LeaderboardClient {

    public record LeaderboardEntry(String playerId, long score) {
    }

    /**
     * A player's position and score on a day's board: as answered by the Leaderboard, or computed
     * from a range (see {@code LeaderboardSlices}).
     */
    public record LeaderboardPosition(String playerId, int position, long score) {
    }

    /** Answer to a score update: the player's position including the accepted score. */
    private record ScoreUpdate(int position) {
    }

    private static final String SERVICE = "leaderboard";
    private static final ParameterizedTypeReference<List<LeaderboardEntry>> ENTRIES = new ParameterizedTypeReference<>() {
    };

    private final RestClient rest;
    private final ResilientCaller caller;

    LeaderboardClient(RestClient.Builder builder, GameProperties properties, ResilientCaller caller) {
        this.rest = builder.baseUrl(properties.external().leaderboardUrl()).build();
        this.caller = caller;
    }

    /**
     * Fetches the player's position on that day's leaderboard.
     *
     * @param playerId the player
     * @param day      the game day of the board
     * @return the player's position and score, or empty if the player has no score that day
     * @throws RuntimeException if the call failed, timed out or was rejected by the bulkhead or circuit breaker
     */
    public Optional<LeaderboardPosition> fetchPosition(String playerId, LocalDate day) {
        return caller.call(SERVICE, () -> {
            try {
                return Optional.ofNullable(rest.get()
                        .uri("/getLeaderboardPosition/{playerId}?day={day}", playerId, day)
                        .retrieve()
                        .body(LeaderboardPosition.class));
            } catch (HttpClientErrorException.NotFound e) {
                return Optional.empty();
            }
        });
    }

    /**
     * Fetches the entries at positions {@code start..end} of that day's leaderboard.
     *
     * @param start the first position, 1-based
     * @param end   the last position, inclusive
     * @param day   the game day of the board
     * @return the entries in rank order; fewer (or none) if the board is shorter
     * @throws RuntimeException if the call failed, timed out or was rejected by the bulkhead or circuit breaker
     */
    public List<LeaderboardEntry> fetchRange(int start, int end, LocalDate day) {
        List<LeaderboardEntry> entries = caller.call(SERVICE, () -> rest.get()
                .uri("/getLeaderboard/{start}/{end}?day={day}", start, end, day)
                .retrieve()
                .body(ENTRIES));
        return entries == null ? List.of() : entries;
    }

    /**
     * Sets the player's total score for that day on the leaderboard.
     * <p>
     * Safe to retry and to reorder: the Leaderboard ignores an update whose {@code version} isn't
     * newer than the one it has.
     *
     * @param playerId the player
     * @param total    the player's total score for the day (absolute, not an increment)
     * @param day      the game day of the board
     * @param version  the version of this total; increases with every change
     * @return the player's position including this total
     * @throws RuntimeException if the call failed, timed out or was rejected by the bulkhead or circuit breaker
     */
    public int updateScore(String playerId, long total, LocalDate day, long version) {
        ScoreUpdate result = caller.call(SERVICE, () -> rest.post()
                .uri("/updateLeaderboardScore/{playerId}/score/{score}?day={day}&version={version}",
                        playerId, total, day, version)
                .retrieve()
                .body(ScoreUpdate.class));
        if (result == null) {
            throw new IllegalStateException("Leaderboard returned no body");
        }
        return result.position();
    }
}
