package com.adhar.kit.metrics.micrometer;

import com.adhar.kit.metrics.api.MetricsService;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@link MetricsService} on a Micrometer {@link MeterRegistry}, the same on every runtime.
 *
 * <p>Micrometer is framework-neutral: Spring Boot, Quarkus ({@code quarkus-micrometer}), Micronaut
 * ({@code micronaut-micrometer}), Helidon and Vert.x ({@code vertx-micrometer-metrics}) all expose a
 * {@code MeterRegistry}, and each of them can add theirs to {@code Metrics.globalRegistry}. The
 * facade therefore needs no per-framework adapter: it records into the registry the container
 * hands over, or into the global registry when there is none.</p>
 *
 * @since 0.1.0
 */
public class MicrometerMetricsService implements MetricsService {

    private final MeterRegistry meterRegistry;

    /**
     * @param meterRegistry the registry meters are registered in
     * @throws IllegalArgumentException if {@code meterRegistry} is {@code null}
     */
    public MicrometerMetricsService(MeterRegistry meterRegistry) {
        if (meterRegistry == null) {
            throw new IllegalArgumentException("MeterRegistry cannot be null");
        }
        this.meterRegistry = meterRegistry;
    }

    /** @return the registry this service records into */
    public MeterRegistry getMeterRegistry() {
        return meterRegistry;
    }

    @Override
    public Counter counter(String name, String... tags) {
        return Counter.builder(name).tags(tags).register(meterRegistry);
    }

    @Override
    public Timer timer(String name, String... tags) {
        return Timer.builder(name).tags(tags).register(meterRegistry);
    }

    @Override
    public <T extends Number> T gauge(String name, Supplier<T> supplier, String... tags) {
        Objects.requireNonNull(supplier, "supplier");
        Gauge.builder(name, supplier, s -> s.get().doubleValue()).tags(tags).register(meterRegistry);
        return supplier.get();
    }

    /**
     * Times the operation. The operation's own exception propagates unchanged (a {@link Supplier}
     * only throws unchecked exceptions), so callers can catch domain exceptions through
     * {@code adhar.traced(...)}.
     */
    @Override
    public <T> T recordTime(String name, Supplier<T> operation) {
        return timer(name).record(operation);
    }

    @Override
    public void increment(String name, String... tags) {
        counter(name, tags).increment();
    }

    @Override
    public void increment(String name, double amount, String... tags) {
        counter(name, tags).increment(amount);
    }
}
