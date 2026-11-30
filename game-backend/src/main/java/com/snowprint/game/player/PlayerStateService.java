package com.snowprint.game.player;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.snowprint.game.common.GameDay;
import com.snowprint.game.common.GameProperties;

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
    private final Duration lastActiveThrottle;

    PlayerStateService(PlayerRepository players, Clock clock, GameProperties properties) {
        this.players = players;
        this.clock = clock;
        this.lastActiveThrottle = properties.player().lastActiveThrottle();
    }

    @Transactional
    public PlayerState load(String playerId) {
        Instant now = clock.instant();
        LocalDate day = GameDay.of(now);
        players.touch(playerId, now, now.minus(lastActiveThrottle));
        return new PlayerState(day, players.lastActive(playerId), players.startsOn(playerId, day));
    }
}
