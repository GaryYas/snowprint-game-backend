package com.snowprint.game.external;

import java.io.IOException;
import java.time.Duration;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import com.snowprint.game.common.GameProperties;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Wraps every call to an external service:
 * <ol>
 *   <li>bulkhead: at most N concurrent calls per service, more fail immediately (virtual threads
 *       would otherwise pile unlimited calls onto a slow service);</li>
 *   <li>circuit breaker: after repeated failures, stop calling the service for a few seconds and
 *       fail fast instead of waiting on timeouts;</li>
 *   <li>retry: one quick retry for calls that are safe to repeat (reads, versioned updates).</li>
 * </ol>
 * Timeouts are set on the HTTP client itself (see {@link ExternalClientsConfig}).
 */
@Component
public class ResilientCaller {

    private final CircuitBreakerRegistry circuitBreakers;
    private final BulkheadRegistry bulkheads;
    private final RetryRegistry retries;

    public ResilientCaller(GameProperties properties, MeterRegistry meters) {
        CircuitBreakerConfig circuitBreakerConfig = CircuitBreakerConfig.custom()
                .slidingWindowSize(50)
                .minimumNumberOfCalls(20)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(5))
                .permittedNumberOfCallsInHalfOpenState(5)
                .recordException(ResilientCaller::isServiceFailure)
                .build();
        BulkheadConfig bulkheadConfig = BulkheadConfig.custom()
                .maxConcurrentCalls(properties.external().bulkheadMaxConcurrent())
                .maxWaitDuration(Duration.ZERO)
                .build();
        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(50))
                .retryOnException(ResilientCaller::isServiceFailure)
                .build();

        this.circuitBreakers = CircuitBreakerRegistry.of(circuitBreakerConfig);
        this.bulkheads = BulkheadRegistry.of(bulkheadConfig);
        this.retries = RetryRegistry.of(retryConfig);

        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(circuitBreakers).bindTo(meters);
        TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(meters);
        TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(meters);
    }

    /**
     * Runs {@code call} against {@code service} with bulkhead, circuit breaker and (if
     * {@code retryable}) one retry.
     */
    public <T> T call(String service, boolean retryable, Supplier<T> call) {
        Supplier<T> decorated = Bulkhead.decorateSupplier(bulkheads.bulkhead(service), call);
        decorated = CircuitBreaker.decorateSupplier(circuitBreakers.circuitBreaker(service), decorated);
        if (retryable) {
            decorated = Retry.decorateSupplier(retries.retry(service), decorated);
        }
        return decorated.get();
    }

    public CircuitBreaker.State state(String service) {
        return circuitBreakers.circuitBreaker(service).getState();
    }

    /** For tests: close all circuit breakers and forget recorded calls. */
    public void resetAll() {
        circuitBreakers.getAllCircuitBreakers().forEach(CircuitBreaker::reset);
    }

    /**
     * Timeouts, connection errors and 5xx count as failures; 4xx answers are the service working.
     * A read timeout that fires while the body is being read surfaces as a plain
     * {@link RestClientException} caused by an {@link IOException}, so that counts too.
     */
    static boolean isServiceFailure(Throwable t) {
        return t instanceof ResourceAccessException
                || t instanceof HttpServerErrorException
                || (t instanceof RestClientException && t.getCause() instanceof IOException);
    }
}
