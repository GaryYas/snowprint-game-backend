package com.snowprint.mocks.config;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.snowprint.mocks.MockProperties;
import com.snowprint.mocks.MockProperties.Level;
import com.snowprint.mocks.faults.FaultInjector;

/** Config Service mock: the levels with their names, daily attempt limits and maximum scores. */
@RestController
class ConfigController {

    record GameConfig(List<Level> levels) {
    }

    private final FaultInjector faults;
    private final GameConfig config;

    ConfigController(FaultInjector faults, MockProperties properties) {
        this.faults = faults;
        this.config = new GameConfig(properties.levels());
    }

    @GetMapping("/getConfig")
    GameConfig config() {
        faults.applyFault("config");
        return config;
    }
}
