package com.adhar.kit.resilience;

import com.adhar.kit.resilience.api.CircuitBreakerService;
import com.adhar.kit.resilience.resilience4j.Resilience4jCircuitBreakerService;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import lombok.extern.slf4j.Slf4j;

import java.util.function.Supplier;

/**
 * Circuit breaker facade on Resilience4j, the same on every runtime.
 *
 * <p>{@link #getInstance()} uses a process-wide {@link CircuitBreakerRegistry} with Resilience4j's
 * default configuration (50% failure rate over a 100-call window, at least 100 calls, 60 s open).
 * A container that has its own registry bean hands it over through
 * {@link #CircuitBreakerFacade(CircuitBreakerRegistry)}: the starter does on Spring Boot (the
 * registry configured from {@code resilience4j.circuitbreaker.*}), and its CDI producer and
 * Micronaut factory do when the container has a {@code CircuitBreakerRegistry} bean.</p>
 *
 * <pre>
 * CircuitBreakerFacade cb = CircuitBreakerFacade.getInstance();
 * String result = cb.execute("payment", () -> callExternalService());
 * </pre>
 *
 * @author Adhar Platform Team
 * @since 1.1.0
 */
@Slf4j
public class CircuitBreakerFacade implements CircuitBreakerService {

    private static volatile CircuitBreakerFacade instance;
    private final CircuitBreakerService delegate;

    /**
     * Creates a facade over any {@link CircuitBreakerService}.
     *
     * @param delegate the service every call is delegated to
     */
    public CircuitBreakerFacade(CircuitBreakerService delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate must not be null");
        }
        this.delegate = delegate;
        log.debug("Initialized CircuitBreakerFacade with {}", delegate.getClass().getSimpleName());
    }

    /**
     * Creates a facade taking its circuit breakers from the given registry.
     *
     * @param circuitBreakerRegistry the container's registry
     */
    public CircuitBreakerFacade(CircuitBreakerRegistry circuitBreakerRegistry) {
        this(new Resilience4jCircuitBreakerService(circuitBreakerRegistry));
    }

    /**
     * Returns the process-wide facade, backed by a default Resilience4j registry.
     *
     * @return the singleton facade
     */
    public static CircuitBreakerFacade getInstance() {
        if (instance == null) {
            synchronized (CircuitBreakerFacade.class) {
                if (instance == null) {
                    instance = new CircuitBreakerFacade(new Resilience4jCircuitBreakerService());
                }
            }
        }
        return instance;
    }

    @Override
    public <T> T execute(String name, Supplier<T> supplier) {
        requireDelegate();
        return delegate.execute(name, supplier);
    }

    @Override
    public <T> T executeWithFallback(String name, Supplier<T> supplier, Supplier<T> fallback) {
        requireDelegate();
        return delegate.executeWithFallback(name, supplier, fallback);
    }

    @Override
    public State getState(String name) {
        requireDelegate();
        return delegate.getState(name);
    }

    @Override
    public Metrics getMetrics(String name) {
        requireDelegate();
        return delegate.getMetrics(name);
    }

    @Override
    public void reset(String name) {
        requireDelegate();
        delegate.reset(name);
    }

    private void requireDelegate() {
        if (delegate == null) {
            throw new IllegalStateException(
                    "CircuitBreakerFacade delegate is not initialized.");
        }
    }
}
