package com.snowprint.game.player;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.snowprint.game.external.ExternalModels.LeaderboardEntry;
import com.snowprint.game.player.LeaderboardSlices.Ranked;

class LeaderboardSlicesTest {

    private static final List<LeaderboardEntry> RANGE = List.of(
            new LeaderboardEntry("a", 70), new LeaderboardEntry("b", 60), new LeaderboardEntry("c", 50),
            new LeaderboardEntry("me", 40), new LeaderboardEntry("d", 30), new LeaderboardEntry("e", 20),
            new LeaderboardEntry("f", 10));

    @Test
    void takesTwoAboveAndBelowWithCorrectPositions() {
        List<Ranked> around = LeaderboardSlices.around(RANGE, 4, "me", 2).orElseThrow();

        assertThat(around).extracting(Ranked::playerId).containsExactly("b", "c", "me", "d", "e");
        assertThat(around).extracting(Ranked::position).containsExactly(5, 6, 7, 8, 9);
    }

    @Test
    void clampsAtTheTopOfTheBoard() {
        List<LeaderboardEntry> top = List.of(new LeaderboardEntry("me", 90), new LeaderboardEntry("x", 80),
                new LeaderboardEntry("y", 70), new LeaderboardEntry("z", 60));

        List<Ranked> around = LeaderboardSlices.around(top, 1, "me", 2).orElseThrow();

        assertThat(around).extracting(Ranked::playerId).containsExactly("me", "x", "y");
        assertThat(around.getFirst().position()).isEqualTo(1);
    }

    @Test
    void isEmptyWhenTheRanksShiftedAndThePlayerIsNotInTheRange() {
        assertThat(LeaderboardSlices.around(RANGE, 4, "someone-else", 2)).isEmpty();
    }
}
