package com.snowprint.game.player;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.snowprint.game.common.GameDay;

/**
 * The database part of getPlayer, in one short transaction on one connection: create or touch
 * the player, read lastActive and today's start counts. The connection is released before the
 * slow part (calls to other services) starts.
 */
@Service
class PlayerStateService {

    record PlayerState(LocalDate day, Instant lastActive, Map<Integer, Integer> startsToday) {
    }

    private final PlayerRepository players;
    private final Clock clock;

    PlayerStateService(PlayerRepository players, Clock clock) {
        this.players = players;
        this.clock = clock;
    }

    @Transactional
    public PlayerState recordActivityAndLoad(String playerId) {
        Instant now = clock.instant();
        LocalDate day = GameDay.of(now);
        players.touch(playerId, now);
        return new PlayerState(day, players.lastActive(playerId), players.startsOn(playerId, day));
    }
}
