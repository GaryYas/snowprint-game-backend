package com.snowprint.game.player;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;


@RestController
class PlayerController {

    private final PlayerService players;

    PlayerController(PlayerService players) {
        this.players = players;
    }

    /**
     * Returns the player's state; see {@link PlayerService#getPlayer}. Has side effects (creates
     * the player, updates lastActive), so the response must never be cached.
     *
     * @param playerId the player
     * @return the player's state, with {@code Cache-Control: no-store}
     */
    @GetMapping("/getPlayer/{playerId}")
    ResponseEntity<GetPlayerResponse> getPlayer(@PathVariable String playerId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(players.getPlayer(playerId));
    }
}
