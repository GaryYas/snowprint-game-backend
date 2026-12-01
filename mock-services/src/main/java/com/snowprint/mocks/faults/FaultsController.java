package com.snowprint.mocks.faults;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.snowprint.mocks.MockProperties.Fault;

/**
 * Admin endpoints to change injected faults while the system runs, e.g.
 * {@code curl -X PUT 'localhost:8081/admin/faults/news?latencyMs=2000&failureRate=0'}.
 */
@RestController
@RequestMapping("/admin/faults")
class FaultsController {

    private final FaultInjector faults;

    FaultsController(FaultInjector faults) {
        this.faults = faults;
    }

    @GetMapping
    Map<String, Fault> all() {
        return faults.allFaults();
    }

    @PutMapping("/{service}")
    Fault set(@PathVariable String service,
              @RequestParam(defaultValue = "0") long latencyMs,
              @RequestParam(defaultValue = "0") double failureRate) {
        Fault fault = new Fault(latencyMs, failureRate);
        faults.setFault(service, fault);
        return fault;
    }
}
