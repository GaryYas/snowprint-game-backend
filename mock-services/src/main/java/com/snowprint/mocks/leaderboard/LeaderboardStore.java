package com.snowprint.mocks.leaderboard;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * One in-memory leaderboard per UTC day. Players are ranked by score (descending), ties by
 * player id. An update is applied only if its version is newer than the stored one, so retried
 * or reordered updates can never move a score backwards.
 * <p>
 * Ranks for reads are served from a sorted snapshot that is rebuilt at most every
 * {@code rebuildInterval} after a change, which keeps reads O(1) and lock-free under load. An
 * update instead returns the player's exact position right away, so the caller never sees a rank
 * that doesn't include its own new score.
 */
@Component
public class LeaderboardStore {

    /** {@code version} is internal: the HTTP API returns only playerId and score. */
    public record Entry(String playerId, long score, @JsonIgnore long version) {
    }

    public record Position(String playerId, int position, long score) {
    }

    /** The stored score after an update, and the player's exact position with that score. */
    public record UpdateResult(boolean applied, long score, long version, int position) {
    }

    private static final Comparator<Entry> RANKING =
            Comparator.comparingLong(Entry::score).reversed().thenComparing(Entry::playerId);

    private final Map<LocalDate, Board> boards = new ConcurrentHashMap<>();
    private final long rebuildIntervalNanos;

    public LeaderboardStore(@Value("${mock.leaderboard.rebuild-interval:50ms}") Duration rebuildInterval) {
        this.rebuildIntervalNanos = rebuildInterval.toNanos();
    }

    /**
     * Sets the player's score on that day's board, unless the stored version is the same or newer.
     *
     * @param day      the game day of the board
     * @param playerId the player
     * @param score    the player's total score for the day
     * @param version  the update's version, or {@code null} to always apply it (the stored version
     *                 then increases by one)
     * @return whether it was applied, the stored score and version, and the player's exact position
     */
    public UpdateResult updateScore(LocalDate day, String playerId, long score, Long version) {
        return board(day).update(playerId, score, version);
    }

    /**
     * Finds the player's position on that day's board (from the read snapshot).
     *
     * @param day      the game day of the board
     * @param playerId the player
     * @return the position and score, or empty if the player has no score that day
     */
    public Optional<Position> findPosition(LocalDate day, String playerId) {
        return board(day).snapshot().position(playerId);
    }

    /**
     * Returns the entries at positions {@code start..end} of that day's board (from the read
     * snapshot).
     *
     * @param day   the game day of the board
     * @param start the first position, 1-based
     * @param end   the last position, inclusive
     * @return the entries in rank order; fewer (or none) if the board is shorter
     */
    public List<Entry> findRange(LocalDate day, int start, int end) {
        return board(day).snapshot().range(start, end);
    }

    private Board board(LocalDate day) {
        return boards.computeIfAbsent(day, d -> new Board());
    }

    private record Snapshot(List<Entry> ranked, Map<String, Integer> indexByPlayer, long builtAtNanos) {

        static final Snapshot EMPTY = new Snapshot(List.of(), Map.of(), 0);

        Optional<Position> position(String playerId) {
            Integer index = indexByPlayer.get(playerId);
            if (index == null) {
                return Optional.empty();
            }
            Entry entry = ranked.get(index);
            return Optional.of(new Position(playerId, index + 1, entry.score()));
        }

        List<Entry> range(int start, int end) {
            int from = Math.min(start - 1, ranked.size());
            int to = Math.min(end, ranked.size());
            return List.copyOf(ranked.subList(from, to));
        }
    }

    private final class Board {
        private final ConcurrentHashMap<String, Entry> byPlayer = new ConcurrentHashMap<>();
        private final AtomicBoolean dirty = new AtomicBoolean();
        private volatile Snapshot snapshot = Snapshot.EMPTY;

        UpdateResult update(String playerId, long score, Long version) {
            boolean[] applied = {false};
            Entry stored = byPlayer.compute(playerId, (id, current) -> {
                if (current != null && version != null && version <= current.version()) {
                    return current;
                }
                applied[0] = true;
                long newVersion = version != null ? version : (current == null ? 1 : current.version() + 1);
                return new Entry(id, score, newVersion);
            });
            if (applied[0]) {
                dirty.set(true);
            }
            int position = 1 + (int) byPlayer.values().stream().filter(e -> RANKING.compare(e, stored) < 0).count();
            return new UpdateResult(applied[0], stored.score(), stored.version(), position);
        }

        Snapshot snapshot() {
            Snapshot current = snapshot;
            if (dirty.get() && System.nanoTime() - current.builtAtNanos() >= rebuildIntervalNanos) {
                synchronized (this) {
                    if (dirty.get() && System.nanoTime() - snapshot.builtAtNanos() >= rebuildIntervalNanos) {
                        dirty.set(false);
                        snapshot = rebuild();
                    }
                    current = snapshot;
                }
            }
            return current;
        }

        private Snapshot rebuild() {
            List<Entry> ranked = new ArrayList<>(byPlayer.values());
            ranked.sort(RANKING);
            Map<String, Integer> index = new HashMap<>(ranked.size() * 2);
            for (int i = 0; i < ranked.size(); i++) {
                index.put(ranked.get(i).playerId(), i);
            }
            return new Snapshot(List.copyOf(ranked), index, System.nanoTime());
        }
    }
}
