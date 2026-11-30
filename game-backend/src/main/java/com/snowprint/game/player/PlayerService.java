package com.snowprint.game.player;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.snowprint.game.cache.ConfigService;
import com.snowprint.game.cache.ExternalDataCache;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.common.Ids;
import com.snowprint.game.external.ExternalModels.GameConfig;
import com.snowprint.game.external.ExternalModels.LeaderboardEntry;
import com.snowprint.game.external.ExternalModels.LeaderboardPosition;
import com.snowprint.game.external.ExternalModels.NewsItem;
import com.snowprint.game.external.LeaderboardClient;
import com.snowprint.game.player.LeaderboardSlices.Ranked;
import com.snowprint.game.player.PlayerStateService.PlayerState;
import com.snowprint.game.player.PlayerView.LeaderboardView;
import com.snowprint.game.player.PlayerView.LevelView;
import com.snowprint.game.player.PlayerView.RankedEntry;

/**
 * getPlayer: our own data from Postgres first (one short transaction), then all other services
 * in parallel on virtual threads, each protected by timeouts, bulkheads and circuit breakers.
 * After {@code deadline} the response is assembled from whatever arrived; missing parts are
 * listed in {@code degraded} instead of failing the request.
 */
@Service
public class PlayerService {

    private static final Logger log = LoggerFactory.getLogger(PlayerService.class);

    /** The player's own entry plus neighbours; both empty if the player has no score today. */
    private record Around(Ranked own, List<Ranked> entries) {
        static final Around NONE = new Around(null, List.of());
    }

    private final PlayerStateService state;
    private final ConfigService configService;
    private final ExternalDataCache cache;
    private final LeaderboardClient leaderboard;
    private final Executor executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Duration deadline;
    private final int newsCount;
    private final int radius;

    PlayerService(PlayerStateService state, ConfigService configService, ExternalDataCache cache,
                  LeaderboardClient leaderboard, GameProperties properties) {
        this.state = state;
        this.configService = configService;
        this.cache = cache;
        this.leaderboard = leaderboard;
        this.deadline = properties.player().deadline();
        this.newsCount = properties.player().newsCount();
        this.radius = properties.player().aroundRadius();
    }

    public PlayerView getPlayer(String rawPlayerId) {
        String playerId = Ids.playerId(rawPlayerId);
        PlayerState own = state.load(playerId);
        LocalDate day = own.day();
        long deadlineNanos = System.nanoTime() + deadline.toNanos();
        Set<String> degraded = new LinkedHashSet<>();

        // Everything independent starts at once. Display names are looked up as soon as the list
        // they belong to arrives, so one slow service only degrades its own part.
        CompletableFuture<GameConfig> configF = CompletableFuture.supplyAsync(configService::current, executor);
        CompletableFuture<List<NewsItem>> newsF = cache.news(newsCount);
        CompletableFuture<List<Ranked>> topF = cache.top(day).thenApply(entries -> LeaderboardSlices.ranked(entries, 1));
        CompletableFuture<Around> aroundF = CompletableFuture.supplyAsync(() -> around(playerId, day), executor);
        CompletableFuture<Map<String, String>> ownNameF = namesOf(List.of(playerId));
        CompletableFuture<Map<String, String>> topNamesF = topF.thenCompose(this::namesOfRanked);
        CompletableFuture<Map<String, String>> aroundNamesF = aroundF.thenCompose(a -> namesOfRanked(a.entries()));

        GameConfig config = await(configF, deadlineNanos, "config", degraded);
        List<NewsItem> news = await(newsF, deadlineNanos, "news", degraded);
        List<Ranked> top = await(topF, deadlineNanos, "leaderboard.top", degraded);
        Around around = await(aroundF, deadlineNanos, "leaderboard.player", degraded);

        // Names only for lists that arrived; a missing list is already reported as degraded.
        List<CompletableFuture<Map<String, String>>> nameParts = new ArrayList<>(List.of(ownNameF));
        if (top != null) {
            nameParts.add(topNamesF);
        }
        if (around != null) {
            nameParts.add(aroundNamesF);
        }
        Map<String, String> names = new HashMap<>();
        for (CompletableFuture<Map<String, String>> part : nameParts) {
            Map<String, String> found = await(part, deadlineNanos, "names", degraded);
            if (found != null) {
                names.putAll(found);
            }
        }
        if (namesMissing(playerId, top, around, names)) {
            degraded.add("names");
        }

        return new PlayerView(playerId, names.get(playerId), own.lastActive(), levels(config, own),
                leaderboardView(day, top, around, names), news, List.copyOf(degraded));
    }

    private Around around(String playerId, LocalDate day) {
        Optional<LeaderboardPosition> position = leaderboard.position(playerId, day);
        for (int attempt = 0; attempt < 2 && position.isPresent(); attempt++) {
            int start = Math.max(1, position.get().position() - radius - 1);
            int end = position.get().position() + radius + 1;
            List<LeaderboardEntry> range = leaderboard.range(start, end, day);
            Optional<List<Ranked>> slice = LeaderboardSlices.around(range, start, playerId, radius);
            if (slice.isPresent()) {
                Ranked own = slice.get().stream().filter(r -> r.playerId().equals(playerId)).findFirst().orElseThrow();
                return new Around(own, slice.get());
            }
            // Ranks shifted between the two calls: ask again once.
            position = leaderboard.position(playerId, day);
        }
        return position
                .map(p -> new Around(new Ranked(playerId, p.position(), p.score()), List.of()))
                .orElse(Around.NONE);
    }

    private CompletableFuture<Map<String, String>> namesOfRanked(List<Ranked> ranked) {
        return namesOf(ranked.stream().map(Ranked::playerId).distinct().toList());
    }

    /** Names for all ids, looked up in parallel; a failed lookup just leaves that name out. */
    private CompletableFuture<Map<String, String>> namesOf(List<String> ids) {
        Map<String, CompletableFuture<String>> lookups = new LinkedHashMap<>();
        ids.forEach(id -> lookups.put(id, cache.displayName(id).exceptionally(failure -> null)));
        return CompletableFuture.allOf(lookups.values().toArray(CompletableFuture[]::new))
                .thenApply(done -> {
                    Map<String, String> names = new LinkedHashMap<>();
                    lookups.forEach((id, lookup) -> {
                        String name = lookup.join();
                        if (name != null) {
                            names.put(id, name);
                        }
                    });
                    return names;
                });
    }

    private static boolean namesMissing(String playerId, List<Ranked> top, Around around, Map<String, String> names) {
        Set<String> shown = new LinkedHashSet<>();
        shown.add(playerId);
        if (top != null) {
            top.forEach(r -> shown.add(r.playerId()));
        }
        if (around != null) {
            around.entries().forEach(r -> shown.add(r.playerId()));
        }
        return !names.keySet().containsAll(shown);
    }

    private static List<LevelView> levels(GameConfig config, PlayerState own) {
        if (config == null) {
            // Config unavailable: still return the counts we own, without names and limits.
            return own.startsToday().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(e -> new LevelView(e.getKey(), null, e.getValue(), null))
                    .toList();
        }
        return config.levels().stream()
                .sorted(Comparator.comparingInt(l -> l.id()))
                .map(l -> new LevelView(l.id(), l.name(), own.startsToday().getOrDefault(l.id(), 0),
                        l.maxAttemptsPerDay()))
                .toList();
    }

    private static LeaderboardView leaderboardView(LocalDate day, List<Ranked> top, Around around,
                                                   Map<String, String> names) {
        RankedEntry player = around == null || around.own() == null ? null : named(around.own(), names);
        List<RankedEntry> aroundEntries = around == null ? null : named(around.entries(), names);
        List<RankedEntry> topEntries = top == null ? null : named(top, names);
        return new LeaderboardView(day, player, aroundEntries, topEntries);
    }

    private static List<RankedEntry> named(List<Ranked> ranked, Map<String, String> names) {
        List<RankedEntry> result = new ArrayList<>(ranked.size());
        ranked.forEach(r -> result.add(named(r, names)));
        return result;
    }

    private static RankedEntry named(Ranked r, Map<String, String> names) {
        return new RankedEntry(r.playerId(), r.position(), r.score(), names.get(r.playerId()));
    }

    /** Waits until the shared deadline; on timeout or failure records the part as degraded. */
    private static <T> T await(CompletableFuture<T> future, long deadlineNanos, String part, Set<String> degraded) {
        try {
            return future.get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException e) {
            log.debug("getPlayer part '{}' missed the deadline", part);
        } catch (ExecutionException e) {
            log.debug("getPlayer part '{}' failed: {}", part, e.getCause().toString());
        }
        degraded.add(part);
        return null;
    }
}
