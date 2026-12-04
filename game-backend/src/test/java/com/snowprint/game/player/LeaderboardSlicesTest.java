package com.snowprint.game.player;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.snowprint.game.leaderboard.LeaderboardClient.LeaderboardEntry;
import com.snowprint.game.leaderboard.LeaderboardClient.LeaderboardPosition;
import com.snowprint.game.player.LeaderboardSlices.LeaderboardWindow;

class LeaderboardSlicesTest {

    private static final List<LeaderboardEntry> RANGE = List.of(
            new LeaderboardEntry("a", 70), new LeaderboardEntry("b", 60), new LeaderboardEntry("c", 50),
            new LeaderboardEntry("me", 40), new LeaderboardEntry("d", 30), new LeaderboardEntry("e", 20),
            new LeaderboardEntry("f", 10));

    @Test
    void takesTwoAboveAndBelowWithCorrectPositions() {
        LeaderboardWindow window = LeaderboardSlices.window(RANGE, 4, "me", 2).orElseThrow();

        assertThat(window.entries()).extracting(LeaderboardPosition::playerId)
                .containsExactly("b", "c", "me", "d", "e");
        assertThat(window.entries()).extracting(LeaderboardPosition::position).containsExactly(5, 6, 7, 8, 9);
        assertThat(window.own()).isEqualTo(new LeaderboardPosition("me", 7, 40));
    }

    @Test
    void clampsAtTheTopOfTheBoard() {
        List<LeaderboardEntry> top = List.of(new LeaderboardEntry("me", 90), new LeaderboardEntry("x", 80),
                new LeaderboardEntry("y", 70), new LeaderboardEntry("z", 60));

        LeaderboardWindow window = LeaderboardSlices.window(top, 1, "me", 2).orElseThrow();

        assertThat(window.entries()).extracting(LeaderboardPosition::playerId).containsExactly("me", "x", "y");
        assertThat(window.own().position()).isEqualTo(1);
    }

    @Test
    void isEmptyWhenTheRanksShiftedAndThePlayerIsNotInTheRange() {
        assertThat(LeaderboardSlices.window(RANGE, 4, "someone-else", 2)).isEmpty();
    }
}
