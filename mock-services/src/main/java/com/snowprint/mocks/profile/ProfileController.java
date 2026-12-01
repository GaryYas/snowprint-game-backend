package com.snowprint.mocks.profile;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.snowprint.mocks.faults.FaultInjector;

/** PlayerProfile Service mock: a stable, made-up display name per player id. */
@RestController
class ProfileController {

    record DisplayName(String playerId, String displayName) {
    }

    private static final List<String> ADJECTIVES =
            List.of("Brave", "Swift", "Clever", "Mighty", "Silent", "Lucky", "Fierce", "Noble");
    private static final List<String> ANIMALS =
            List.of("Otter", "Falcon", "Wolf", "Tiger", "Badger", "Raven", "Lynx", "Bear");

    private final FaultInjector faults;

    ProfileController(FaultInjector faults) {
        this.faults = faults;
    }

    @GetMapping("/getPlayerDisplayName/{playerId}")
    DisplayName displayName(@PathVariable String playerId) {
        faults.applyFault("profile");
        int hash = Math.abs(playerId.hashCode());
        String name = ADJECTIVES.get(hash % ADJECTIVES.size()) + " "
                + ANIMALS.get((hash / ADJECTIVES.size()) % ANIMALS.size()) + " " + (hash % 100);
        return new DisplayName(playerId, name);
    }
}
