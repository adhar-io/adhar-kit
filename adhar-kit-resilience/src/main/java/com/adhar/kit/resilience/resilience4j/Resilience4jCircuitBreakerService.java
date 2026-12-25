package com.adhar.kit.resilience.resilience4j;

import com.adhar.kit.resilience.api.CircuitBreakerService;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.extern.slf4j.Slf4j;

import java.util.function.Supplier;

/**
 * {@link CircuitBreakerService} on a Resilience4j {@link CircuitBreakerRegistry}, the same on
 * every runtime.
 *
 * <p>Resilience4j has no framework dependency, so one implementation serves Spring Boot, Quarkus,
 * Micronaut, Helidon, Vert.x and plain Java. Circuit breakers are created on first use from the
 * registry's default configuration (or a named configuration the registry already holds).</p>
 *
 * <p>{@link #executeWithFallback} lets the circuit breaker see the failure first and only then
 * answers with the fallback, so failures still count towards opening the circuit, and an open
 * circuit ({@code CallNotPermittedException}) is answered by the fallback without calling the
 * operation.</p>
 *
 * @since 0.1.0
 */
@Slf4j
public class Resilience4jCircuitBreakerService implements CircuitBreakerService {

    private final CircuitBreakerRegistry circuitBreakerRegistry;

    /** Uses a registry with Resilience4j's default circuit breaker configuration. */
    public Resilience4jCircuitBreakerService() {
        this(CircuitBreakerRegistry.ofDefaults());
    }

    /**
     * @param circuitBreakerRegistry the registry circuit breakers are taken from
     */
    public Resilience4jCircuitBreakerService(CircuitBreakerRegistry circuitBreakerRegistry) {
        if (circuitBreakerRegistry == null) {
            throw new IllegalArgumentException("circuitBreakerRegistry must not be null");
        }
        this.circuitBreakerRegistry = circuitBreakerRegistry;
    }

    /** @return the registry this service takes its circuit breakers from */
    public CircuitBreakerRegistry getCircuitBreakerRegistry() {
        return circuitBreakerRegistry;
    }

    @Override
    public <T> T execute(String name, Supplier<T> supplier) {
        return circuitBreakerRegistry.circuitBreaker(name).executeSupplier(supplier);
    }

    @Override
    public <T> T executeWithFallback(String name, Supplier<T> supplier, Supplier<T> fallback) {
        try {
            return circuitBreakerRegistry.circuitBreaker(name).executeSupplier(supplier);
        } catch (RuntimeException e) {
            log.debug("Circuit breaker {} rejected or failed the call ({}); using the fallback",
                    name, e.getClass().getSimpleName());
            return fallback.get();
        }
    }

    @Override
    public State getState(String name) {
        return mapState(circuitBreakerRegistry.circuitBreaker(name).getState());
    }

    @Override
    public Metrics getMetrics(String name) {
        CircuitBreaker.Metrics metrics = circuitBreakerRegistry.circuitBreaker(name).getMetrics();
        return new Metrics() {
            @Override
            public float getFailureRate() {
                return metrics.getFailureRate();
            }

            @Override
            public int getNumberOfSuccessfulCalls() {
                return (int) metrics.getNumberOfSuccessfulCalls();
            }

            @Override
            public int getNumberOfFailedCalls() {
                return (int) metrics.getNumberOfFailedCalls();
            }

            @Override
            public int getNumberOfNotPermittedCalls() {
                return (int) metrics.getNumberOfNotPermittedCalls();
            }
        };
    }

    @Override
    public void reset(String name) {
        circuitBreakerRegistry.circuitBreaker(name).reset();
    }

    private static State mapState(CircuitBreaker.State state) {
        return switch (state) {
            case OPEN -> State.OPEN;
            case HALF_OPEN -> State.HALF_OPEN;
            case DISABLED -> State.DISABLED;
            case FORCED_OPEN -> State.FORCED_OPEN;
            default -> State.CLOSED;
        };
    }
}
