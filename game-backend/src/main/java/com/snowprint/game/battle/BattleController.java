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

    /**
     * Starts a battle; see {@link BattleService#startBattle}.
     *
     * @param playerId       the player
     * @param levelId        the level to start
     * @param idempotencyKey optional; repeating a request with the same key returns the same battle
     * @return the started battle
     */
    @PostMapping("/startBattle/{playerId}/levelId/{levelId}")
    StartBattleResponse startBattle(@PathVariable String playerId, @PathVariable int levelId,
                              @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return battles.startBattle(playerId, levelId, idempotencyKey);
    }

    /**
     * Completes a battle with its score; see {@link BattleService#completeBattle}.
     *
     * @param playerId the player who started the battle
     * @param battleId the battle
     * @param score    the battle's score
     * @return the battle's day, the player's new daily total and leaderboard position
     */
    @PostMapping("/completeBattle/{playerId}/battleId/{battleId}/score/{score}")
    CompleteBattleResponse completeBattle(@PathVariable String playerId, @PathVariable String battleId,
                                   @PathVariable int score) {
        return battles.completeBattle(playerId, battleId, score);
    }
}
