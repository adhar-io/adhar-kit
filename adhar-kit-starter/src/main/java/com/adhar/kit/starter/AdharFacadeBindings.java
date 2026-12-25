package com.adhar.kit.starter;

import com.adhar.kit.metrics.MetricsFacade;
import com.adhar.kit.resilience.CircuitBreakerFacade;
import com.adhar.kit.tracing.TracingFacade;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.OpenTelemetry;

/**
 * Binds an {@link AdharFacade} to the observability and resilience infrastructure a container
 * already runs, so the facade records into the same {@link MeterRegistry}, creates spans with the
 * same {@link OpenTelemetry} and shares circuit breakers with the same
 * {@link CircuitBreakerRegistry} as the rest of the application.
 *
 * <p>The starter's CDI producer (Quarkus, Helidon MP) and Micronaut factory call it with the beans
 * the container has. On Helidon SE, Vert.x or plain Java call it yourself once, at startup, when
 * you build those objects:</p>
 * <pre>{@code
 * AdharFacadeBindings.bind(AdharFacade.getInstance(), meterRegistry, openTelemetry, null);
 * }</pre>
 *
 * <p>Without a binding the facade still works: metrics go to {@code Metrics.globalRegistry}, spans
 * to {@code GlobalOpenTelemetry}, circuit breakers to a default Resilience4j registry.</p>
 *
 * @since 0.1.0
 */
public final class AdharFacadeBindings {

    private AdharFacadeBindings() {
    }

    /**
     * Binds the facade to whichever of the given objects are not {@code null}.
     *
     * @param facade                 the facade to bind
     * @param meterRegistry          the container's registry, or {@code null} to keep the current one
     * @param openTelemetry          the container's OpenTelemetry, or {@code null} to keep the current one
     * @param circuitBreakerRegistry the container's registry, or {@code null} to keep the current one
     * @return {@code facade}
     */
    public static AdharFacade bind(AdharFacade facade,
                                   MeterRegistry meterRegistry,
                                   OpenTelemetry openTelemetry,
                                   CircuitBreakerRegistry circuitBreakerRegistry) {
        if (facade == null) {
            throw new IllegalArgumentException("facade must not be null");
        }
        if (meterRegistry != null) {
            facade.setMetrics(new MetricsFacade(meterRegistry));
        }
        if (openTelemetry != null) {
            facade.setTracing(new TracingFacade(openTelemetry));
        }
        if (circuitBreakerRegistry != null) {
            facade.setResilience(new CircuitBreakerFacade(circuitBreakerRegistry));
        }
        return facade;
    }
}
