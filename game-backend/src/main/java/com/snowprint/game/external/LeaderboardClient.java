package com.snowprint.game.external;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import com.snowprint.game.external.ExternalModels.LeaderboardEntry;
import com.snowprint.game.external.ExternalModels.LeaderboardPosition;
import com.snowprint.game.external.ExternalModels.UpdateResult;

/**
 * Leaderboard Service. Every call carries the game {@code day}; updates also carry a
 * {@code version} so that the Leaderboard ignores updates older than what it already has
 * (documented API extension, see README).
 */
@Component
public class LeaderboardClient {

    private static final String SERVICE = "leaderboard";
    private static final ParameterizedTypeReference<List<LeaderboardEntry>> ENTRIES = new ParameterizedTypeReference<>() {
    };

    private final RestClient rest;
    private final ResilientCaller caller;

    LeaderboardClient(@Qualifier("leaderboardRestClient") RestClient rest, ResilientCaller caller) {
        this.rest = rest;
        this.caller = caller;
    }

    /** The player's position on that day's board, or empty if the player has no score that day. */
    public Optional<LeaderboardPosition> position(String playerId, LocalDate day) {
        return caller.call(SERVICE, true, () -> {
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

    /** Entries at positions {@code start..end} (1-based, inclusive) of that day's board. */
    public List<LeaderboardEntry> range(int start, int end, LocalDate day) {
        List<LeaderboardEntry> entries = caller.call(SERVICE, true, () -> rest.get()
                .uri("/getLeaderboard/{start}/{end}?day={day}", start, end, day)
                .retrieve()
                .body(ENTRIES));
        return entries == null ? List.of() : entries;
    }

    /** Sets the player's total for that day; safe to retry and to reorder thanks to {@code version}. */
    public UpdateResult update(String playerId, long total, LocalDate day, long version) {
        return caller.call(SERVICE, true, () -> rest.post()
                .uri("/updateLeaderboardScore/{playerId}/score/{score}?day={day}&version={version}",
                        playerId, total, day, version)
                .retrieve()
                .body(UpdateResult.class));
    }
}
