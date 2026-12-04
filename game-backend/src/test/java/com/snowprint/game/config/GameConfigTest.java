package com.snowprint.game.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

/** A malformed config must fail to parse, so it can never replace the last good one. */
class GameConfigTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final LevelConfig LEVEL_1 = new LevelConfig(1, "Frozen Outpost", 3, 1000);

    @Test
    void acceptsAValidConfig() throws Exception {
        GameConfig config = JSON.readValue("""
                {"levels": [{"id": 1, "name": "Frozen Outpost", "maxAttemptsPerDay": 3, "maxScore": 1000},
                            {"id": 2, "name": "Closed", "maxAttemptsPerDay": 0, "maxScore": 0}]}
                """, GameConfig.class);

        assertThat(config.levels()).hasSize(2);
        assertThat(config.findLevel(1)).contains(LEVEL_1);
    }

    @Test
    void refusesAConfigWithoutLevels() {
        assertThatThrownBy(() -> JSON.readValue("{}", GameConfig.class)).hasRootCauseMessage("config has no levels");
        assertThatThrownBy(() -> JSON.readValue("{\"levels\": null}", GameConfig.class))
                .hasRootCauseMessage("config has no levels");
        assertThatThrownBy(() -> new GameConfig(List.of())).hasMessage("config has no levels");
    }

    @Test
    void refusesDuplicateLevelIdsAndNullEntries() {
        assertThatThrownBy(() -> new GameConfig(List.of(LEVEL_1, new LevelConfig(1, "Other", 5, 500))))
                .hasMessage("config has duplicate level ids");
        assertThatThrownBy(() -> new GameConfig(Arrays.asList(LEVEL_1, null)))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void refusesALevelWithoutNameOrWithNegativeLimits() {
        assertThatThrownBy(() -> new LevelConfig(1, null, 3, 1000)).hasMessage("level 1 has no name");
        assertThatThrownBy(() -> new LevelConfig(1, " ", 3, 1000)).hasMessage("level 1 has no name");
        assertThatThrownBy(() -> new LevelConfig(1, "x", -1, 1000)).hasMessage("level 1 has a negative limit");
        assertThatThrownBy(() -> new LevelConfig(1, "x", 3, -1)).hasMessage("level 1 has a negative limit");
    }
}
