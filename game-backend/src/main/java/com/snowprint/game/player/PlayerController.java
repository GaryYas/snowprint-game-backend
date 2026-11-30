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

    /** Returns (or creates) the aggregated player state. Has side effects, so never cacheable. */
    @GetMapping("/getPlayer/{playerId}")
    ResponseEntity<GetPlayerResponse> getPlayer(@PathVariable String playerId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(players.getPlayer(playerId));
    }
}
