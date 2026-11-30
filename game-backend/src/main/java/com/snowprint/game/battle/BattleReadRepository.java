package com.snowprint.game.battle;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

interface BattleReadRepository extends JpaRepository<BattleEntity, UUID> {
}
