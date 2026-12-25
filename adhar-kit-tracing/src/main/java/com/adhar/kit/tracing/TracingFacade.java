package com.adhar.kit.tracing;

import com.adhar.kit.tracing.api.TracingService;
import com.adhar.kit.tracing.otel.OpenTelemetryTracingService;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import lombok.extern.slf4j.Slf4j;

import java.util.function.Supplier;

/**
 * Tracing facade: spans on OpenTelemetry, the same on every runtime.
 *
 * <p>{@link #getInstance()} creates spans through {@link GlobalOpenTelemetry}, looked up on each
 * span, so it works on Quarkus, Micronaut, Helidon, Vert.x and plain Java wherever the application
 * installed an OpenTelemetry SDK (and does nothing, while still running the code, where it did
 * not). A container that has an {@code OpenTelemetry} bean hands it over through
 * {@link #TracingFacade(OpenTelemetry)}: the starter's CDI producer and Micronaut factory do. On
 * Spring Boot the starter binds the facade to Micrometer Tracing's {@code Tracer} instead
 * ({@code SpringTracingAdapter}).</p>
 *
 * @author Adhar Platform Team
 * @since 1.1.0
 */
@Slf4j
public class TracingFacade implements TracingService {

    private static volatile TracingFacade instance;
    private final TracingService delegate;

    /**
     * Creates a facade over any {@link TracingService}.
     *
     * @param delegate the service every call is delegated to
     */
    public TracingFacade(TracingService delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate must not be null");
        }
        this.delegate = delegate;
        log.debug("Initialized TracingFacade with {}", delegate.getClass().getSimpleName());
    }

    /**
     * Creates a facade creating spans through the given {@code OpenTelemetry}.
     *
     * @param openTelemetry the container's {@code OpenTelemetry} instance
     */
    public TracingFacade(OpenTelemetry openTelemetry) {
        this(new OpenTelemetryTracingService(openTelemetry));
    }

    /**
     * Returns the process-wide facade, creating spans through {@link GlobalOpenTelemetry}.
     *
     * @return the singleton TracingFacade
     */
    public static TracingFacade getInstance() {
        if (instance == null) {
            synchronized (TracingFacade.class) {
                if (instance == null) {
                    instance = new TracingFacade(new OpenTelemetryTracingService());
                }
            }
        }
        return instance;
    }

    @Override
    public SpanBuilder spanBuilder(String name) {
        return delegate.spanBuilder(name);
    }

    @Override
    public <T> T executeInSpan(String name, Supplier<T> operation) {
        return delegate.executeInSpan(name, operation);
    }

    @Override
    public void executeInSpan(String name, Runnable operation) {
        delegate.executeInSpan(name, operation);
    }

    @Override
    public String getCurrentTraceId() {
        return delegate.getCurrentTraceId();
    }

    @Override
    public String getCurrentSpanId() {
        return delegate.getCurrentSpanId();
    }

    @Override
    public void addTag(String key, String value) {
        delegate.addTag(key, value);
    }

    @Override
    public void addEvent(String name) {
        delegate.addEvent(name);
    }
}
