-- Players: created on first request, last_active touched (throttled) by every endpoint.
CREATE TABLE player (
    id          TEXT        PRIMARY KEY,
    created_at  TIMESTAMPTZ NOT NULL,
    last_active TIMESTAMPTZ NOT NULL
);

-- How many battles a player started per level per UTC day. The daily limit is enforced
-- atomically with INSERT ... ON CONFLICT ... DO UPDATE ... WHERE count < max.
CREATE TABLE daily_level_starts (
    player_id TEXT    NOT NULL REFERENCES player (id),
    level_id  INT     NOT NULL,
    day       DATE    NOT NULL,
    count     INT     NOT NULL,
    PRIMARY KEY (player_id, level_id, day)
);

-- One row per battle. A battle belongs to the UTC day it was started. max_score is the level's
-- maximum, fixed when the battle starts: completing a battle doesn't need the Config service,
-- and a level changed mid-battle can't change the rules of a running battle.
CREATE TABLE battle (
    id              UUID        PRIMARY KEY,
    player_id       TEXT        NOT NULL REFERENCES player (id),
    level_id        INT         NOT NULL,
    max_score       INT         NOT NULL,
    day             DATE        NOT NULL,
    status          TEXT        NOT NULL CHECK (status IN ('STARTED', 'COMPLETED')),
    score           INT,
    idempotency_key TEXT,
    started_at      TIMESTAMPTZ NOT NULL,
    completed_at    TIMESTAMPTZ,
    CONSTRAINT battle_idempotency UNIQUE (player_id, idempotency_key)
);
CREATE INDEX battle_player_idx ON battle (player_id);

-- A player's total score per UTC day. version increases with every change and is sent
-- to the Leaderboard so that older updates arriving late are ignored.
CREATE TABLE daily_score (
    player_id TEXT   NOT NULL REFERENCES player (id),
    day       DATE   NOT NULL,
    total     BIGINT NOT NULL,
    version   BIGINT NOT NULL,
    PRIMARY KEY (player_id, day)
);

-- Outbox-style "to do" for the Leaderboard: the latest total per player and day that still
-- has to be delivered. Written in the same transaction as daily_score; deleted once delivered
-- or given up on, so it holds only pending rows.
CREATE TABLE leaderboard_sync (
    player_id       TEXT        NOT NULL REFERENCES player (id),
    day             DATE        NOT NULL,
    total           BIGINT      NOT NULL,
    version         BIGINT      NOT NULL,
    attempts        INT         NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (player_id, day)
);
CREATE INDEX leaderboard_sync_due_idx ON leaderboard_sync (next_attempt_at);

-- Last good config from the Config service, so a restart during a Config outage still works.
CREATE TABLE config_snapshot (
    id         INT         PRIMARY KEY CHECK (id = 1),
    payload    TEXT        NOT NULL,
    fetched_at TIMESTAMPTZ NOT NULL
);
