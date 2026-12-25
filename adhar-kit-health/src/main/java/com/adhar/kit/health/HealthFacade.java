package com.adhar.kit.health;

import com.adhar.kit.health.api.HealthService;
import com.adhar.kit.health.registry.RegistryHealthService;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;
import java.util.function.Supplier;

/**
 * Health facade: named health, liveness and readiness checks, the same on every runtime.
 *
 * <p>The checks live in a {@link RegistryHealthService}, which needs no framework, so the facade
 * behaves identically on Spring Boot, Quarkus, Micronaut, Helidon, Vert.x and plain Java. Exposing
 * the result over HTTP is the framework's job (Spring Boot actuator, SmallRye Health, Micronaut
 * management, Helidon health, a Vert.x route): call {@link #getHealth()},
 * {@link #getLiveness()} or {@link #getReadiness()} from there.</p>
 *
 * <p><b>Usage Example:</b></p>
 * <pre>{@code
 * HealthFacade health = HealthFacade.getInstance();
 *
 * // Register database health check
 * health.registerReadinessCheck("database", () -> {
 *     try {
 *         dataSource.getConnection().close();
 *         return HealthService.HealthStatus.UP;
 *     } catch (Exception e) {
 *         return HealthService.HealthStatus.DOWN;
 *     }
 * });
 *
 * // Check overall health
 * HealthService.HealthStatus status = health.getHealth();
 * }</pre>
 *
 * @author Adhar Platform Team
 * @since 1.1.0
 */
@Slf4j
public class HealthFacade implements HealthService {

    private static volatile HealthFacade instance;
    private final HealthService delegate;

    private HealthFacade() {
        this(new RegistryHealthService());
    }

    /**
     * Creates a facade over any {@link HealthService}.
     *
     * @param delegate the service every call is delegated to
     */
    public HealthFacade(HealthService delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate must not be null");
        }
        this.delegate = delegate;
        log.debug("Initialized HealthFacade with {}", delegate.getClass().getSimpleName());
    }

    /**
     * Returns the process-wide facade, backed by a {@link RegistryHealthService}.
     *
     * @return the singleton facade
     */
    public static HealthFacade getInstance() {
        if (instance == null) {
            synchronized (HealthFacade.class) {
                if (instance == null) {
                    instance = new HealthFacade();
                }
            }
        }
        return instance;
    }

    @Override
    public void registerHealthCheck(String name, Supplier<HealthStatus> healthCheck) {
        delegate.registerHealthCheck(name, healthCheck);
    }

    @Override
    public void registerLivenessCheck(String name, Supplier<HealthStatus> livenessCheck) {
        delegate.registerLivenessCheck(name, livenessCheck);
    }

    @Override
    public void registerReadinessCheck(String name, Supplier<HealthStatus> readinessCheck) {
        delegate.registerReadinessCheck(name, readinessCheck);
    }

    @Override
    public HealthStatus getHealth() {
        return delegate.getHealth();
    }

    @Override
    public HealthStatus getLiveness() {
        return delegate.getLiveness();
    }

    @Override
    public HealthStatus getReadiness() {
        return delegate.getReadiness();
    }

    @Override
    public Map<String, HealthStatus> getDetailedHealth() {
        return delegate.getDetailedHealth();
    }

    @Override
    public boolean unregisterHealthCheck(String name) {
        return delegate.unregisterHealthCheck(name);
    }

    @Override
    public boolean hasHealthCheck(String name) {
        return delegate.hasHealthCheck(name);
    }
}

