package com.snowprint.game.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Ticker;

/**
 * The freshness rules, with a fake clock and an executor that runs the queued loads only when the
 * test says so: no test sleeps, and "in the background" is explicit.
 */
class RefreshingCacheFactoryTest {

    private static final Duration TTL = Duration.ofSeconds(10);
    private static final Duration KEEP_FOR = Duration.ofMinutes(10);

    private final AtomicLong nanos = new AtomicLong();
    private final Ticker ticker = nanos::get;
    private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
    private final Executor executor = tasks::add;
    private final AtomicInteger loads = new AtomicInteger();
    private final AtomicBoolean failing = new AtomicBoolean();

    private final Function<String, String> loader = key -> {
        if (failing.get()) {
            throw new IllegalStateException("service down");
        }
        return "v" + loads.incrementAndGet();
    };

    private final AsyncLoadingCache<String, String> cache =
            RefreshingCacheFactory.create("test", TTL, KEEP_FOR, 10, executor, ticker, loader);

    @Test
    void servesFromMemoryWithinTheTtl() throws Exception {
        assertThat(get()).isEqualTo("v1");
        advance(TTL.minusSeconds(1));
        assertThat(get()).isEqualTo("v1");
        assertThat(loads).hasValue(1);
    }

    @Test
    void afterTheTtlServesTheOldValueOnceAndReloadsInTheBackground() throws Exception {
        assertThat(get()).isEqualTo("v1");
        advance(TTL.plusSeconds(1));

        CompletableFuture<String> stale = cache.get("k");
        assertThat(stale).isCompletedWithValue("v1");   // served at once, without waiting for the reload
        runQueuedTasks();                               // the reload this read started
        assertThat(get()).isEqualTo("v2");
    }

    @Test
    void keepsTheLastKnownValueWhileReloadsFail() throws Exception {
        assertThat(get()).isEqualTo("v1");
        failing.set(true);

        advance(TTL.plusSeconds(1));
        assertThat(get()).isEqualTo("v1");
        advance(Duration.ofMinutes(5));
        assertThat(get()).isEqualTo("v1");
    }

    @Test
    void dropsTheLastKnownValueAfterKeepFor() throws Exception {
        assertThat(get()).isEqualTo("v1");
        failing.set(true);
        advance(KEEP_FOR.plusSeconds(1));

        assertThatThrownBy(this::get).isInstanceOf(ExecutionException.class)
                .hasRootCauseMessage("service down");
    }

    @Test
    void aFailedFirstLoadIsNotCached() throws Exception {
        failing.set(true);
        assertThatThrownBy(this::get).isInstanceOf(ExecutionException.class);

        failing.set(false);
        assertThat(get()).isEqualTo("v1");
    }

    @Test
    void aZeroTtlAlwaysLoads() throws Exception {
        AsyncLoadingCache<String, String> uncached =
                RefreshingCacheFactory.create("test", Duration.ZERO, KEEP_FOR, 10, executor, ticker, loader);

        assertThat(get(uncached)).isEqualTo("v1");
        assertThat(get(uncached)).isEqualTo("v2");
    }

    private String get() throws Exception {
        return get(cache);
    }

    /** Reads the key and runs whatever the read queued, as the real executor would. */
    private String get(AsyncLoadingCache<String, String> from) throws Exception {
        CompletableFuture<String> value = from.get("k");
        runQueuedTasks();
        return value.get(1, TimeUnit.SECONDS);
    }

    private void runQueuedTasks() {
        for (Runnable task; (task = tasks.poll()) != null; ) {
            task.run();
        }
    }

    private void advance(Duration duration) {
        nanos.addAndGet(duration.toNanos());
    }
}
