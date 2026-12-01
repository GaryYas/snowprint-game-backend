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
 * Wraps every call to an external service (all of them are safe to repeat: reads and versioned
 * updates):
 * <ol>
 *   <li>bulkhead: at most N concurrent calls per service, more fail immediately (virtual threads
 *       would otherwise pile unlimited calls onto a slow service);</li>
 *   <li>circuit breaker: after repeated failures, stop calling the service for a few seconds and
 *       fail fast instead of waiting on timeouts;</li>
 *   <li>retry: one quick retry on a service failure.</li>
 * </ol>
 * Timeouts are set on the HTTP client itself (see {@link ExternalClientsConfig}).
 */
@Component
public class ResilientCaller {

    private final CircuitBreakerRegistry circuitBreakers;
    private final BulkheadRegistry bulkheads;
    private final RetryRegistry retries;

    public ResilientCaller(GameProperties properties, MeterRegistry meters) {
        this.circuitBreakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(50)
                .minimumNumberOfCalls(20)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(5))
                .permittedNumberOfCallsInHalfOpenState(5)
                .recordException(ResilientCaller::isServiceFailure)
                .build());
        this.bulkheads = BulkheadRegistry.of(BulkheadConfig.custom()
                .maxConcurrentCalls(properties.external().bulkheadMaxConcurrent())
                .maxWaitDuration(Duration.ZERO)
                .build());
        this.retries = RetryRegistry.of(RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(50))
                .retryOnException(ResilientCaller::isServiceFailure)
                .build());

        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(circuitBreakers).bindTo(meters);
        TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheads).bindTo(meters);
        TaggedRetryMetrics.ofRetryRegistry(retries).bindTo(meters);
    }

    /**
     * Runs a call to an external service with bulkhead, circuit breaker and one retry.
     *
     * @param service the service name ({@code config}, {@code news}, {@code profile} or
     *                {@code leaderboard}); each has its own bulkhead and circuit breaker
     * @param call    the HTTP call
     * @param <T>     the call's result type
     * @return the call's result
     * @throws RuntimeException the call's last failure, or a rejection by the bulkhead or the open
     *         circuit breaker
     */
    public <T> T call(String service, Supplier<T> call) {
        Supplier<T> decorated = Bulkhead.decorateSupplier(bulkheads.bulkhead(service), call);
        decorated = CircuitBreaker.decorateSupplier(circuitBreakers.circuitBreaker(service), decorated);
        return Retry.decorateSupplier(retries.retry(service), decorated).get();
    }

    /** Closes all circuit breakers and forgets their recorded calls. For tests. */
    public void resetCircuitBreakers() {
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
