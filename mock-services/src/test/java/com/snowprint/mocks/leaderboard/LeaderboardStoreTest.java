package com.snowprint.mocks.leaderboard;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;

import org.junit.jupiter.api.Test;

class LeaderboardStoreTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);

    private final LeaderboardStore store = new LeaderboardStore(Duration.ZERO);

    @Test
    void ranksByScoreDescendingWithTiesByPlayerId() {
        store.update(DAY, "p2", 300, 1L);
        store.update(DAY, "p1", 300, 1L);
        store.update(DAY, "p3", 500, 1L);

        assertThat(store.range(DAY, 1, 3)).extracting(LeaderboardStore.Entry::playerId)
                .containsExactly("p3", "p1", "p2");
        assertThat(store.position(DAY, "p2")).hasValueSatisfying(p -> assertThat(p.position()).isEqualTo(3));
    }

    @Test
    void ignoresAnUpdateWithAnOlderOrEqualVersion() {
        store.update(DAY, "p1", 450, 2L);

        LeaderboardStore.UpdateResult late = store.update(DAY, "p1", 300, 1L);
        LeaderboardStore.UpdateResult duplicate = store.update(DAY, "p1", 450, 2L);

        assertThat(late.applied()).isFalse();
        assertThat(duplicate.applied()).isFalse();
        assertThat(store.position(DAY, "p1")).hasValueSatisfying(p -> assertThat(p.score()).isEqualTo(450));
    }

    @Test
    void anUpdateReturnsTheNewPositionEvenBeforeTheReadSnapshotIsRebuilt() {
        LeaderboardStore slowSnapshots = new LeaderboardStore(Duration.ofMinutes(1));
        slowSnapshots.update(DAY, "p1", 500, 1L);
        slowSnapshots.range(DAY, 1, 10);                        // builds the read snapshot

        LeaderboardStore.UpdateResult newPlayer = slowSnapshots.update(DAY, "p2", 300, 1L);
        LeaderboardStore.UpdateResult overtakes = slowSnapshots.update(DAY, "p2", 900, 2L);

        assertThat(newPlayer.position()).isEqualTo(2);
        assertThat(overtakes.position()).isEqualTo(1);
    }

    @Test
    void keepsOneBoardPerDay() {
        store.update(DAY, "p1", 420, 1L);
        store.update(DAY.plusDays(1), "p1", 50, 1L);

        assertThat(store.position(DAY, "p1")).hasValueSatisfying(p -> assertThat(p.score()).isEqualTo(420));
        assertThat(store.position(DAY.plusDays(1), "p1")).hasValueSatisfying(p -> assertThat(p.score()).isEqualTo(50));
    }

    @Test
    void rangeBeyondTheEndReturnsWhatExists() {
        store.update(DAY, "p1", 10, 1L);

        assertThat(store.range(DAY, 1, 10)).hasSize(1);
        assertThat(store.range(DAY, 5, 10)).isEmpty();
    }
}
