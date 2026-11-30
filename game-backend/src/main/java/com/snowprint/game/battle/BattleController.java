package com.snowprint.game.battle;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;


/** Battle endpoints. POST because they change state (documented change from the assignment). */
@RestController
class BattleController {

    private final BattleService battles;

    BattleController(BattleService battles) {
        this.battles = battles;
    }

    @PostMapping("/startBattle/{playerId}/levelId/{levelId}")
    StartBattleResponse startBattle(@PathVariable String playerId, @PathVariable int levelId,
                              @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return battles.startBattle(playerId, levelId, idempotencyKey);
    }

    @PostMapping("/completeBattle/{playerId}/battleId/{battleId}/score/{score}")
    CompleteBattleResponse completeBattle(@PathVariable String playerId, @PathVariable String battleId,
                                   @PathVariable int score) {
        return battles.completeBattle(playerId, battleId, score);
    }
}
