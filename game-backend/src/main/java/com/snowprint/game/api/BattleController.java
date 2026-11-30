package com.snowprint.game.api;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.snowprint.game.battle.BattleResults.CompletedBattle;
import com.snowprint.game.battle.BattleResults.StartedBattle;
import com.snowprint.game.battle.BattleService;

/** Battle endpoints. POST because they change state (documented change from the assignment). */
@RestController
class BattleController {

    private final BattleService battles;

    BattleController(BattleService battles) {
        this.battles = battles;
    }

    @PostMapping("/startBattle/{playerId}/levelId/{levelId}")
    StartedBattle startBattle(@PathVariable String playerId, @PathVariable int levelId,
                              @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return battles.startBattle(playerId, levelId, idempotencyKey);
    }

    @PostMapping("/completeBattle/{playerId}/battleId/{battleId}/score/{score}")
    CompletedBattle completeBattle(@PathVariable String playerId, @PathVariable String battleId,
                                   @PathVariable int score) {
        return battles.completeBattle(playerId, battleId, score);
    }
}
