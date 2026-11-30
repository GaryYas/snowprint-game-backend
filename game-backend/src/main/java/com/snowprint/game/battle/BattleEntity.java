package com.snowprint.game.battle;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.hibernate.annotations.Immutable;

/**
 * Read-only JPA view of a battle, used to explain why a completion was refused (not found,
 * expired, already completed). All writes go through {@link BattleRepository}'s atomic SQL;
 * the entity is never loaded and modified in the same transaction as those statements.
 */
@Entity
@Immutable
@Table(name = "battle")
public class BattleEntity {

    public enum Status { STARTED, COMPLETED }

    @Id
    private UUID id;

    @Column(name = "player_id")
    private String playerId;

    @Column(name = "level_id")
    private int levelId;

    private LocalDate day;

    @Enumerated(EnumType.STRING)
    private Status status;

    private Integer score;

    @Column(name = "started_at")
    private Instant startedAt;

    protected BattleEntity() {
    }

    public UUID id() {
        return id;
    }

    public String playerId() {
        return playerId;
    }

    public int levelId() {
        return levelId;
    }

    public LocalDate day() {
        return day;
    }

    public Status status() {
        return status;
    }

    public Integer score() {
        return score;
    }

    public Instant startedAt() {
        return startedAt;
    }
}
