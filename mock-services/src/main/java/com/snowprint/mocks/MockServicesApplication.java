package com.snowprint.mocks;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * In-memory mocks of the four external services the game backend depends on:
 * Leaderboard, PlayerProfile, News and Config. Each mock can be slowed down or made to fail
 * (see {@link com.snowprint.mocks.faults.FaultInjector}) to exercise the backend's resilience.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class MockServicesApplication {

    /**
     * Starts the mock services.
     *
     * @param args command-line arguments, passed to Spring Boot
     */
    public static void main(String[] args) {
        SpringApplication.run(MockServicesApplication.class, args);
    }
}
