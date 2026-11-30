package com.snowprint.game.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.snowprint.game.external.ExternalModels.LeaderboardEntry;

/** Pure helpers to turn leaderboard ranges into ranked entries. */
final class LeaderboardSlices {

    record Ranked(String playerId, int position, long score) {
    }

    private LeaderboardSlices() {
    }

    /** Assigns positions {@code startPosition, startPosition + 1, ...} to a range. */
    static List<Ranked> ranked(List<LeaderboardEntry> range, int startPosition) {
        List<Ranked> result = new ArrayList<>(range.size());
        for (int i = 0; i < range.size(); i++) {
            LeaderboardEntry entry = range.get(i);
            result.add(new Ranked(entry.playerId(), startPosition + i, entry.score()));
        }
        return result;
    }

    /**
     * The player and up to {@code radius} entries above and below, found by player id inside a
     * range fetched around the player's last known position. Searching by id (not by position)
     * keeps the result correct when ranks shifted between the two calls. Empty if the player
     * isn't in the range.
     */
    static Optional<List<Ranked>> around(List<LeaderboardEntry> range, int startPosition, String playerId,
                                         int radius) {
        int index = -1;
        for (int i = 0; i < range.size(); i++) {
            if (range.get(i).playerId().equals(playerId)) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            return Optional.empty();
        }
        List<Ranked> all = ranked(range, startPosition);
        int from = Math.max(0, index - radius);
        int to = Math.min(all.size(), index + radius + 1);
        return Optional.of(List.copyOf(all.subList(from, to)));
    }
}
