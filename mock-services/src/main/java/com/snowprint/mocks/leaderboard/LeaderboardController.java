package com.snowprint.mocks.leaderboard;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.snowprint.mocks.faults.FaultInjector;
import com.snowprint.mocks.leaderboard.LeaderboardStore.Position;
import com.snowprint.mocks.leaderboard.LeaderboardStore.UpdateResult;

/**
 * Leaderboard Service mock. Endpoints follow the assignment; the documented extension is the
 * optional {@code day} parameter (default: today, UTC) on every call and the optional
 * {@code version} parameter on updates.
 */
@RestController
class LeaderboardController {

    record LeaderboardEntry(String playerId, long score) {
    }

    private static final int MAX_RANGE = 100;

    private final LeaderboardStore store;
    private final FaultInjector faults;

    LeaderboardController(LeaderboardStore store, FaultInjector faults) {
        this.store = store;
        this.faults = faults;
    }

    @GetMapping("/getLeaderboardPosition/{playerId}")
    Position position(@PathVariable String playerId,
                      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
        faults.apply("leaderboard");
        return store.position(dayOrToday(day), playerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "player has no score on this day"));
    }

    @GetMapping("/getLeaderboard/{startPosition}/{endPosition}")
    List<LeaderboardEntry> range(@PathVariable int startPosition, @PathVariable int endPosition,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day) {
        faults.apply("leaderboard");
        if (startPosition < 1 || endPosition < startPosition || endPosition - startPosition >= MAX_RANGE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "invalid range");
        }
        return store.range(dayOrToday(day), startPosition, endPosition).stream()
                .map(e -> new LeaderboardEntry(e.playerId(), e.score()))
                .toList();
    }

    @PostMapping("/updateLeaderboardScore/{playerId}/score/{score}")
    UpdateResult update(@PathVariable String playerId, @PathVariable long score,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate day,
                        @RequestParam(required = false) Long version) {
        faults.apply("leaderboard");
        if (score < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "score must not be negative");
        }
        return store.update(dayOrToday(day), playerId, score, version);
    }

    private static LocalDate dayOrToday(LocalDate day) {
        return day != null ? day : LocalDate.now(ZoneOffset.UTC);
    }
}
