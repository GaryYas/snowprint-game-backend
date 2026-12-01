package com.snowprint.game.cache;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;

/**
 * A cache of another service's data with explicit freshness rules:
 * <ol>
 *   <li>younger than {@code ttl}: returned from memory;</li>
 *   <li>older: refreshed, and the caller waits up to {@code refreshWait} for the new value, so
 *       while the service is healthy data is never older than {@code ttl}, even after a quiet
 *       period;</li>
 *   <li>refresh slow or failing: the last known value is returned instead (it is kept for at
 *       most {@code keepFor}), so an outage degrades freshness, not availability.</li>
 * </ol>
 * Caffeine coalesces concurrent loads and refreshes of the same key (no stampede), and loads run
 * on {@code executor}, outside the cache's map lock: on Java 21 a blocking HTTP call inside it
 * would pin the virtual thread. A {@code ttl} of 0 disables caching: every call loads.
 */
public final class RefreshingCache<K, V> {

    private record Stamped<V>(V value, long loadedAtNanos) {
    }

    private final Function<K, V> loader;
    private final Executor executor;
    private final long ttlNanos;
    private final long refreshWaitMillis;
    private final AsyncLoadingCache<K, Stamped<V>> cache;

    public RefreshingCache(Duration ttl, Duration refreshWait, Duration keepFor, long maxSize, Executor executor,
                    Function<K, V> loader) {
        this.loader = loader;
        this.executor = executor;
        this.ttlNanos = ttl.toNanos();
        this.refreshWaitMillis = refreshWait.toMillis();
        this.cache = ttl.isZero() ? null : Caffeine.newBuilder()
                .executor(executor)
                .maximumSize(maxSize)
                .expireAfterWrite(keepFor)
                .buildAsync(key -> new Stamped<>(loader.apply(key), System.nanoTime()));
    }

    /**
     * Returns the value for a key, following the freshness rules above.
     *
     * @param key the key
     * @return a future with the value: fresh, or the last known value if refreshing is slow or
     *         fails; it fails only if nothing can be loaded and no value is known
     */
    public CompletableFuture<V> get(K key) {
        if (cache == null) {
            return CompletableFuture.supplyAsync(() -> loader.apply(key), executor);
        }
        CompletableFuture<Stamped<V>> current = cache.getIfPresent(key);
        if (current == null || !current.isDone() || current.isCompletedExceptionally()) {
            return cache.get(key).thenApply(Stamped::value);
        }
        Stamped<V> known = current.join();
        if (System.nanoTime() - known.loadedAtNanos() < ttlNanos) {
            return CompletableFuture.completedFuture(known.value());
        }
        return cache.synchronous().refresh(key)
                .exceptionally(failure -> known)
                .completeOnTimeout(known, refreshWaitMillis, TimeUnit.MILLISECONDS)
                .thenApply(Stamped::value);
    }

    /** Forgets all values, so the next call for any key loads again. */
    public void invalidateAll() {
        if (cache != null) {
            cache.synchronous().invalidateAll();
        }
    }
}
