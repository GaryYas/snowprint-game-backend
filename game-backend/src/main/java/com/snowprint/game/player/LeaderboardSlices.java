package com.snowprint.game.player;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import com.snowprint.game.leaderboard.LeaderboardClient.LeaderboardEntry;
import com.snowprint.game.leaderboard.LeaderboardClient.LeaderboardPosition;

/** Pure helpers to turn leaderboard ranges into entries with their positions. */
final class LeaderboardSlices {

    /** The player's own entry and the entries shown around it; both empty if not on the board. */
    record LeaderboardWindow(LeaderboardPosition own, List<LeaderboardPosition> entries) {
        static final LeaderboardWindow NONE = new LeaderboardWindow(null, List.of());
    }

    private LeaderboardSlices() {
    }

    /** Assigns positions {@code startPosition, startPosition + 1, ...} to a range. */
    static List<LeaderboardPosition> ranked(List<LeaderboardEntry> range, int startPosition) {
        return IntStream.range(0, range.size())
                .mapToObj(i -> new LeaderboardPosition(range.get(i).playerId(), startPosition + i,
                        range.get(i).score()))
                .toList();
    }

    /**
     * The player and up to {@code radius} entries above and below, found by player id inside a
     * range fetched around the player's last known position. Searching by id (not by position)
     * keeps the result correct when ranks shifted between the two calls. Empty if the player
     * isn't in the range.
     */
    static Optional<LeaderboardWindow> window(List<LeaderboardEntry> range, int startPosition, String playerId,
                                              int radius) {
        List<LeaderboardPosition> playerPositions = ranked(range, startPosition);
        for (int index = 0; index < playerPositions.size(); index++) {
            if (playerPositions.get(index).playerId().equals(playerId)) {
                int from = Math.max(0, index - radius);
                int to = Math.min(playerPositions.size(), index + radius + 1);
                return Optional.of(new LeaderboardWindow(playerPositions.get(index),
                        playerPositions.subList(from, to)));
            }
        }
        return Optional.empty();
    }
}
