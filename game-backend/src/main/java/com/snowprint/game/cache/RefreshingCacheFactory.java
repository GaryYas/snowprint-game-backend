package com.snowprint.game.cache;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;

/**
 * Creates Caffeine caches for other services' data, with these freshness rules:
 * <ol>
 *   <li>younger than {@code ttl}: returned from memory;</li>
 *   <li>older: still returned at once, and reloaded in the background, so the next caller gets
 *       the new value (after a quiet period, one caller can get a value older than {@code ttl});</li>
 *   <li>reload failing: the last known value stays in use, for at most {@code keepFor} after it was
 *       loaded, so an outage degrades freshness, not availability. A failed load is logged as a
 *       warning, at most once a minute per cache.</li>
 * </ol>
 * Caffeine shares concurrent loads of the same key (no stampede), and loads run on
 * {@code executor}, outside the cache's map lock: on Java 21 a blocking HTTP call inside it would
 * pin the virtual thread. A failed first load isn't cached, so the next call tries again. A
 * {@code ttl} of 0 disables caching: every call loads.
 * <p>
 * A loader must not return {@code null}: Caffeine doesn't cache it, so every call would load again.
 */
public final class RefreshingCacheFactory {

    private static final Logger log = LoggerFactory.getLogger(RefreshingCacheFactory.class);
    private static final long WARN_EVERY_NANOS = Duration.ofMinutes(1).toNanos();

    private RefreshingCacheFactory() {
    }

    /**
     * Creates a cache following the rules above.
     *
     * @param name     what is cached, for log lines (e.g. {@code "news"})
     * @param ttl      how long a value is served without reloading; 0 disables caching
     * @param keepFor  how long the last known value stays in use after it was loaded
     * @param maxSize  the maximum number of keys
     * @param executor runs the loads
     * @param ticker   the time source ({@link Ticker#systemTicker()}; a fake one in tests)
     * @param loader   loads the value for a key; never returns {@code null}
     * @return the cache
     */
    public static <K, V> AsyncLoadingCache<K, V> create(String name, Duration ttl, Duration keepFor, long maxSize,
                                                        Executor executor, Ticker ticker, Function<K, V> loader) {
        Caffeine<Object, Object> builder = Caffeine.newBuilder()
                .executor(executor)
                .ticker(ticker)
                .maximumSize(maxSize);
        if (ttl.isZero()) {
            builder.expireAfterWrite(Duration.ZERO);
        } else {
            builder.refreshAfterWrite(ttl).expireAfterWrite(keepFor);
        }
        AtomicLong lastWarnNanos = new AtomicLong(ticker.read() - WARN_EVERY_NANOS);
        return builder.buildAsync(key -> {
            try {
                return loader.apply(key);
            } catch (RuntimeException e) {
                long now = ticker.read();
                long last = lastWarnNanos.get();
                if (now - last >= WARN_EVERY_NANOS && lastWarnNanos.compareAndSet(last, now)) {
                    log.warn("Loading {} for {} failed; the last known value stays in use if there is one: {}",
                            name, key, e.toString());
                }
                throw e;
            }
        });
    }
}
