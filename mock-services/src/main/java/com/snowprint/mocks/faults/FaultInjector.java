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
 * Makes a mock slow or failing on demand. Every mock endpoint calls {@link #apply(String)}
 * first. Faults start from configuration and can be changed at runtime through
 * {@link FaultsController}.
 */
@Component
public class FaultInjector {

    private final Map<String, Fault> faults = new ConcurrentHashMap<>();

    public FaultInjector(MockProperties properties) {
        faults.putAll(properties.faults());
    }

    public void apply(String service) {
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

    public void set(String service, Fault fault) {
        faults.put(service, fault);
    }

    public Map<String, Fault> all() {
        return Map.copyOf(faults);
    }
}
