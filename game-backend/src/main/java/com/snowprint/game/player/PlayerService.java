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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import com.snowprint.game.config.ConfigService;
import com.snowprint.game.cache.ExternalDataCache;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.common.Ids;
import com.snowprint.game.config.GameConfig;
import com.snowprint.game.leaderboard.LeaderboardClient.LeaderboardPosition;
import com.snowprint.game.external.NewsClient.NewsItem;
import com.snowprint.game.leaderboard.LeaderboardClient;
import com.snowprint.game.player.LeaderboardSlices.LeaderboardWindow;
import com.snowprint.game.player.LeaderboardSlices.Ranked;
import com.snowprint.game.player.PlayerStateService.PlayerState;
import com.snowprint.game.player.GetPlayerResponse.LeaderboardView;
import com.snowprint.game.player.GetPlayerResponse.LevelView;
import com.snowprint.game.player.GetPlayerResponse.RankedEntry;

/**
 * getPlayer: our own data from Postgres first (one short transaction), then all other services
 * in parallel on virtual threads, each protected by timeouts, bulkheads and circuit breakers.
 * After {@code deadline} the response is assembled from whatever arrived; missing parts are
 * listed in {@code degraded} instead of failing the request.
 */
@Service
public class PlayerService {

    private static final Logger log = LoggerFactory.getLogger(PlayerService.class);

    private final PlayerStateService state;
    private final ConfigService configService;
    private final ExternalDataCache cache;
    private final LeaderboardClient leaderboard;
    private final Executor executor;
    private final Duration deadline;
    private final int newsCount;
    private final int radius;

    PlayerService(PlayerStateService state, ConfigService configService, ExternalDataCache cache,
                  LeaderboardClient leaderboard, GameProperties properties,
                  @Qualifier("applicationTaskExecutor") Executor executor) {
        this.state = state;
        this.configService = configService;
        this.cache = cache;
        this.leaderboard = leaderboard;
        this.executor = executor;
        this.deadline = properties.player().deadline();
        this.newsCount = properties.player().newsCount();
        this.radius = properties.player().aroundRadius();
    }

    /**
     * Returns the player's state: lastActive, the levels with today's starts, the leaderboard and
     * the news.
     * <p>
     * Parts from other services that fail or miss the deadline are left out and listed in
     * {@code degraded}, instead of failing the request.
     *
     * @param rawPlayerId the player id from the URL, not yet validated; the player is created on
     *                    first contact
     * @return the player's state, possibly partial
     * @throws com.snowprint.game.common.ApiException 400 {@code INVALID_PLAYER_ID}
     */
    public GetPlayerResponse getPlayer(String rawPlayerId) {
        String playerId = Ids.validPlayerId(rawPlayerId);
        PlayerState playerState = state.recordActivityAndLoad(playerId);
        LocalDate day = playerState.day();
        long deadlineNanos = System.nanoTime() + deadline.toNanos();
        Set<String> degraded = new LinkedHashSet<>();

        // Everything independent starts at once. Display names are looked up as soon as the list
        // they belong to arrives, so one slow service only degrades its own part.
        CompletableFuture<GameConfig> configFuture = CompletableFuture.supplyAsync(configService::currentConfig, executor);
        CompletableFuture<List<NewsItem>> newsFuture = cache.latestNews(newsCount);
        CompletableFuture<List<Ranked>> topEntriesFuture =
                cache.topEntries(day).thenApply(entries -> LeaderboardSlices.ranked(entries, 1));
        CompletableFuture<LeaderboardWindow> windowFuture =
                CompletableFuture.supplyAsync(() -> loadPlayerWindow(playerId, day), executor);
        CompletableFuture<Map<String, String>> ownNameFuture = namesOf(Stream.of(playerId));
        CompletableFuture<Map<String, String>> topNamesFuture =
                topEntriesFuture.thenCompose(entries -> namesOf(entries.stream().map(Ranked::playerId)));
        CompletableFuture<Map<String, String>> windowNamesFuture =
                windowFuture.thenCompose(w -> namesOf(w.entries().stream().map(Ranked::playerId)));

        GameConfig config = await(configFuture, deadlineNanos, "config", degraded);
        List<NewsItem> news = await(newsFuture, deadlineNanos, "news", degraded);
        List<Ranked> topEntries = await(topEntriesFuture, deadlineNanos, "leaderboard.top", degraded);
        LeaderboardWindow window = await(windowFuture, deadlineNanos, "leaderboard.player", degraded);

        // Names of everyone shown, within the same deadline; a missing list is already reported.
        List<CompletableFuture<Map<String, String>>> nameParts = new ArrayList<>(List.of(ownNameFuture));
        if (topEntries != null) {
            nameParts.add(topNamesFuture);
        }
        if (window != null) {
            nameParts.add(windowNamesFuture);
        }
        await(CompletableFuture.allOf(nameParts.toArray(CompletableFuture[]::new)), deadlineNanos, "names", degraded);
        Map<String, String> namesByPlayerId = new HashMap<>();
        nameParts.forEach(part -> namesByPlayerId.putAll(part.getNow(Map.of())));
        Stream<String> shown = Stream.of(Stream.of(playerId),
                        topEntries == null ? Stream.<String>empty() : topEntries.stream().map(Ranked::playerId),
                        window == null ? Stream.<String>empty() : window.entries().stream().map(Ranked::playerId))
                .flatMap(ids -> ids);
        if (shown.anyMatch(id -> !namesByPlayerId.containsKey(id))) {
            degraded.add("names");
        }

        return new GetPlayerResponse(playerId, namesByPlayerId.get(playerId), playerState.lastActive(),
                levels(config, playerState), leaderboardView(day, topEntries, window, namesByPlayerId), news,
                List.copyOf(degraded));
    }

    /**
     * The player's own entry and up to {@code radius} neighbours: normally two Leaderboard calls
     * (position, then range), up to five if ranks shift in between. The range is one wider on each
     * side, so a rank that moves by one between the two calls is still found.
     */
    private LeaderboardWindow loadPlayerWindow(String playerId, LocalDate day) {
        Optional<LeaderboardPosition> position = leaderboard.fetchPosition(playerId, day);
        for (int attempt = 0; attempt < 2 && position.isPresent(); attempt++) {
            int start = Math.max(1, position.get().position() - radius - 1);
            int end = position.get().position() + radius + 1;
            Optional<LeaderboardWindow> window =
                    LeaderboardSlices.window(leaderboard.fetchRange(start, end, day), start, playerId, radius);
            if (window.isPresent()) {
                return window.get();
            }
            // Ranks shifted by more than the slack between the two calls: ask again once.
            position = leaderboard.fetchPosition(playerId, day);
        }
        return position
                .map(p -> new LeaderboardWindow(new Ranked(playerId, p.position(), p.score()), List.of()))
                .orElse(LeaderboardWindow.NONE);
    }

    /** Names for all ids, looked up in parallel; a failed lookup just leaves that name out. */
    private CompletableFuture<Map<String, String>> namesOf(Stream<String> ids) {
        Map<String, CompletableFuture<String>> lookups = new LinkedHashMap<>();
        ids.distinct().forEach(id -> lookups.put(id, cache.displayName(id).exceptionally(failure -> null)));
        return CompletableFuture.allOf(lookups.values().toArray(CompletableFuture[]::new))
                .thenApply(done -> {
                    Map<String, String> namesByPlayerId = new HashMap<>();
                    lookups.forEach((id, lookup) -> {
                        if (lookup.join() != null) {
                            namesByPlayerId.put(id, lookup.join());
                        }
                    });
                    return namesByPlayerId;
                });
    }

    private static List<LevelView> levels(GameConfig config, PlayerState playerState) {
        if (config == null) {
            // Config unavailable: still return the counts we own, without names and limits.
            return playerState.startsToday().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(e -> new LevelView(e.getKey(), null, e.getValue(), null))
                    .toList();
        }
        return config.levels().stream()
                .sorted(Comparator.comparingInt(l -> l.id()))
                .map(l -> new LevelView(l.id(), l.name(), playerState.startsToday().getOrDefault(l.id(), 0),
                        l.maxAttemptsPerDay()))
                .toList();
    }

    private static LeaderboardView leaderboardView(LocalDate day, List<Ranked> topEntries, LeaderboardWindow window,
                                                   Map<String, String> namesByPlayerId) {
        RankedEntry player = window == null || window.own() == null ? null : named(window.own(), namesByPlayerId);
        List<RankedEntry> around = window == null ? null : named(window.entries(), namesByPlayerId);
        List<RankedEntry> top = topEntries == null ? null : named(topEntries, namesByPlayerId);
        return new LeaderboardView(day, player, around, top);
    }

    private static List<RankedEntry> named(List<Ranked> ranked, Map<String, String> namesByPlayerId) {
        return ranked.stream().map(r -> named(r, namesByPlayerId)).toList();
    }

    private static RankedEntry named(Ranked r, Map<String, String> namesByPlayerId) {
        return new RankedEntry(r.playerId(), r.position(), r.score(), namesByPlayerId.get(r.playerId()));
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
