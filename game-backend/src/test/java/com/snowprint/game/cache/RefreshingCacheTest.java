package com.snowprint.game.cache;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

class RefreshingCacheTest {

    private static final Duration TTL = Duration.ofMillis(100);

    private final AtomicInteger version = new AtomicInteger();
    private final AtomicReference<String> mode = new AtomicReference<>("ok");

    private final Function<String, String> loader = key -> {
        switch (mode.get()) {
            case "fail" -> throw new IllegalStateException("service down");
            case "slow" -> sleep(2000);
            default -> { }
        }
        return "v" + version.incrementAndGet();
    };

    private final RefreshingCache<String, String> cache = new RefreshingCache<>(TTL, Duration.ofMillis(50),
            Duration.ofMinutes(10), 10, Executors.newVirtualThreadPerTaskExecutor(), loader);

    @Test
    void servesFromMemoryWithinTheTtl() throws Exception {
        assertThat(get()).isEqualTo("v1");
        assertThat(get()).isEqualTo("v1");
    }

    @Test
    void neverServesDataOlderThanTheTtlWhileTheServiceIsHealthy() throws Exception {
        assertThat(get()).isEqualTo("v1");
        sleep(150);
        assertThat(get()).isEqualTo("v2");
    }

    @Test
    void servesTheLastKnownValueWhenARefreshFails() throws Exception {
        assertThat(get()).isEqualTo("v1");
        sleep(150);
        mode.set("fail");
        assertThat(get()).isEqualTo("v1");
    }

    @Test
    void servesTheLastKnownValueWhenARefreshIsTooSlow() throws Exception {
        assertThat(get()).isEqualTo("v1");
        sleep(150);
        mode.set("slow");
        long started = System.nanoTime();
        assertThat(get()).isEqualTo("v1");
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)).isLessThan(500);
    }

    @Test
    void aZeroTtlAlwaysLoads() throws Exception {
        RefreshingCache<String, String> uncached = new RefreshingCache<>(Duration.ZERO, Duration.ofMillis(50),
                Duration.ofMinutes(10), 10, Executors.newVirtualThreadPerTaskExecutor(), loader);
        assertThat(uncached.get("k").get(1, TimeUnit.SECONDS)).isEqualTo("v1");
        assertThat(uncached.get("k").get(1, TimeUnit.SECONDS)).isEqualTo("v2");
    }

    private String get() throws Exception {
        return cache.get("k").get(1, TimeUnit.SECONDS);
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
