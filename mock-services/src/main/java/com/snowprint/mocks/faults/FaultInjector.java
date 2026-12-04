package com.snowprint.mocks.faults;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.snowprint.mocks.MockProperties;
import com.snowprint.mocks.MockProperties.Fault;

/**
 * Makes a mock slow or failing on demand. Every mock endpoint calls {@link #applyFault(String)}
 * first. Faults start from configuration and can be changed at runtime through
 * {@link FaultsController}.
 */
@Component
public class FaultInjector {

    private final Map<String, Fault> faults = new ConcurrentHashMap<>();

    public FaultInjector(MockProperties properties) {
        faults.putAll(properties.faults());
    }

    /**
     * Applies the service's configured fault: waits for its latency, then fails a share of calls.
     *
     * @param service the service name ({@code leaderboard}, {@code profile}, {@code news} or
     *                {@code config})
     * @throws ResponseStatusException 503 for the configured share of calls
     */
    public void applyFault(String service) {
        Fault fault = faults.getOrDefault(service, Fault.NONE);
        if (fault.latencyMs() > 0) {
            try {
                Thread.sleep(fault.latencyMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (fault.failureRate() > 0 && ThreadLocalRandom.current().nextDouble() < fault.failureRate()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, service + " mock: injected failure");
        }
    }

    /**
     * Sets the fault of a service, replacing the previous one.
     *
     * @param service the service name
     * @param fault   latency and failure rate; {@link Fault#NONE} for a healthy service
     */
    public void setFault(String service, Fault fault) {
        faults.put(service, fault);
    }

    /**
     * Returns the current faults.
     *
     * @return service name → fault, for every service that has one
     */
    public Map<String, Fault> allFaults() {
        return Map.copyOf(faults);
    }
}
