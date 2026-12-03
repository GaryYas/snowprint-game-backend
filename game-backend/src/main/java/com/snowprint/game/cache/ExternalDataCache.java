package com.snowprint.game.cache;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Ticker;
import com.snowprint.game.common.GameProperties;
import com.snowprint.game.leaderboard.LeaderboardClient.LeaderboardEntry;
import com.snowprint.game.external.NewsClient.NewsItem;
import com.snowprint.game.leaderboard.LeaderboardClient;
import com.snowprint.game.external.NewsClient;
import com.snowprint.game.external.ProfileClient;

/**
 * Short-lived in-memory copies of other services' data that is the same for every player (news,
 * top list) or rarely changes (display names); freshness rules in {@link RefreshingCacheFactory}. The
 * config has its own {@link com.snowprint.game.config.ConfigService}. Never cached: the player's
 * own leaderboard position (must be fresh) and our own data (Postgres is the source of truth).
 */
@Component
public class ExternalDataCache {

    /** Names rarely change, and during a Profile outage an old name is better than none. */
    private static final Duration KEEP_NAMES = Duration.ofHours(24);
    /** One key: the configured news count. */
    private static final int NEWS_MAX_SIZE = 1;
    /** Today's board, plus yesterday's for the moment around midnight when both can be asked for. */
    private static final int TOP_MAX_SIZE = 2;

    private final AsyncLoadingCache<Integer, List<NewsItem>> news;
    private final AsyncLoadingCache<LocalDate, List<LeaderboardEntry>> top;
    /** Optional, because Caffeine doesn't cache {@code null}: a player without a name is cached too. */
    private final AsyncLoadingCache<String, Optional<String>> names;
    private final int newsCount;

    ExternalDataCache(GameProperties properties, NewsClient newsClient, LeaderboardClient leaderboardClient,
                      ProfileClient profileClient, @Qualifier("applicationTaskExecutor") Executor executor) {
        GameProperties.Caches caches = properties.caches();
        int topSize = properties.player().topSize();
        Ticker ticker = Ticker.systemTicker();
        this.newsCount = properties.player().newsCount();
        this.news = RefreshingCacheFactory.create("news", caches.newsTtl(), caches.maxStale(), NEWS_MAX_SIZE,
                executor, ticker, newsClient::fetchLatest);
        this.top = RefreshingCacheFactory.create("leaderboard.top", caches.topTtl(), caches.maxStale(), TOP_MAX_SIZE,
                executor, ticker, day -> leaderboardClient.fetchRange(1, topSize, day));
        this.names = RefreshingCacheFactory.create("names", caches.namesTtl(), KEEP_NAMES, caches.namesMaxSize(),
                executor, ticker, profileClient::fetchDisplayName);
    }

    /**
     * Returns the latest {@code game.player.news-count} news items, cached.
     *
     * @return a future with the news items, newest first
     */
    public CompletableFuture<List<NewsItem>> latestNews() {
        return news.get(newsCount);
    }

    /**
     * Returns the top of that day's leaderboard, cached.
     *
     * @param day the game day
     * @return a future with the top entries in rank order
     */
    public CompletableFuture<List<LeaderboardEntry>> topEntries(LocalDate day) {
        return top.get(day);
    }

    /**
     * Returns a player's display name, cached.
     *
     * @param playerId the player
     * @return a future with the display name, empty if the service has none
     */
    public CompletableFuture<Optional<String>> displayName(String playerId) {
        return names.get(playerId);
    }

    /** Forgets all cached news, top lists and names. For tests. */
    public void invalidateAll() {
        news.synchronous().invalidateAll();
        top.synchronous().invalidateAll();
        names.synchronous().invalidateAll();
    }
}
