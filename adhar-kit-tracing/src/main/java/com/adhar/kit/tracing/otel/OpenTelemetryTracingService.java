package com.adhar.kit.tracing.otel;

import com.adhar.kit.tracing.api.TracingService;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * {@link TracingService} on the OpenTelemetry API, the same on every runtime.
 *
 * <p>Quarkus ({@code quarkus-opentelemetry}), Micronaut ({@code micronaut-tracing-opentelemetry}),
 * Helidon ({@code helidon-telemetry}) and Vert.x ({@code vertx-opentelemetry}) all run on an
 * {@link OpenTelemetry} instance; the kit takes the one the container provides, or
 * {@link GlobalOpenTelemetry} when there is none. Spans are therefore exported by whatever the
 * application configured, and nested correctly with the framework's own server and client spans.</p>
 *
 * <p>The {@code OpenTelemetry} is looked up on every span, not once: an application that sets
 * {@code GlobalOpenTelemetry} after the facade was first used still gets real spans, and until it
 * is set spans are no-ops ({@link GlobalOpenTelemetry#getOrNoop()} never installs anything
 * itself, so it cannot block a framework's later {@code GlobalOpenTelemetry.set}).</p>
 *
 * @since 0.1.0
 */
public class OpenTelemetryTracingService implements TracingService {

    /** Instrumentation scope name of the spans the kit creates. */
    public static final String INSTRUMENTATION_SCOPE = "com.adhar.kit";

    private final Supplier<OpenTelemetry> openTelemetry;

    /** Uses {@link GlobalOpenTelemetry}, looked up on every span. */
    public OpenTelemetryTracingService() {
        this(GlobalOpenTelemetry::getOrNoop);
    }

    /**
     * @param openTelemetry the container's {@code OpenTelemetry} instance
     */
    public OpenTelemetryTracingService(OpenTelemetry openTelemetry) {
        this(supplierOf(openTelemetry));
    }

    /**
     * @param openTelemetry supplies the {@code OpenTelemetry} to use for each span
     */
    public OpenTelemetryTracingService(Supplier<OpenTelemetry> openTelemetry) {
        this.openTelemetry = Objects.requireNonNull(openTelemetry, "openTelemetry");
    }

    private static Supplier<OpenTelemetry> supplierOf(OpenTelemetry openTelemetry) {
        Objects.requireNonNull(openTelemetry, "openTelemetry");
        return () -> openTelemetry;
    }

    private Tracer tracer() {
        return openTelemetry.get().getTracer(INSTRUMENTATION_SCOPE);
    }

    @Override
    public SpanBuilder spanBuilder(String name) {
        return new OtelSpanBuilder(tracer().spanBuilder(name));
    }

    @Override
    public <T> T executeInSpan(String name, Supplier<T> operation) {
        io.opentelemetry.api.trace.Span span = tracer().spanBuilder(name).startSpan();
        try (Scope ignored = span.makeCurrent()) {
            return operation.get();
        } catch (RuntimeException | Error e) {
            span.recordException(e);
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            span.end();
        }
    }

    @Override
    public void executeInSpan(String name, Runnable operation) {
        executeInSpan(name, () -> {
            operation.run();
            return null;
        });
    }

    @Override
    public String getCurrentTraceId() {
        SpanContext context = io.opentelemetry.api.trace.Span.current().getSpanContext();
        return context.isValid() ? context.getTraceId() : null;
    }

    @Override
    public String getCurrentSpanId() {
        SpanContext context = io.opentelemetry.api.trace.Span.current().getSpanContext();
        return context.isValid() ? context.getSpanId() : null;
    }

    @Override
    public void addTag(String key, String value) {
        io.opentelemetry.api.trace.Span.current().setAttribute(key, value);
    }

    @Override
    public void addEvent(String name) {
        io.opentelemetry.api.trace.Span.current().addEvent(name);
    }

    private static final class OtelSpanBuilder implements SpanBuilder {

        private final io.opentelemetry.api.trace.SpanBuilder builder;
        private final java.util.List<String> events = new java.util.ArrayList<>();

        OtelSpanBuilder(io.opentelemetry.api.trace.SpanBuilder builder) {
            this.builder = builder;
        }

        @Override
        public SpanBuilder tag(String key, String value) {
            builder.setAttribute(key, value);
            return this;
        }

        @Override
        public SpanBuilder event(String name) {
            events.add(name);
            return this;
        }

        @Override
        public TracingService.Span start() {
            io.opentelemetry.api.trace.Span span = builder.startSpan();
            events.forEach(span::addEvent);
            return new OtelSpan(span);
        }
    }

    private static final class OtelSpan implements TracingService.Span {

        private final io.opentelemetry.api.trace.Span span;

        OtelSpan(io.opentelemetry.api.trace.Span span) {
            this.span = span;
        }

        @Override
        public void end() {
            span.end();
        }

        @Override
        public void addEvent(String name) {
            span.addEvent(name);
        }

        @Override
        public void setTag(String key, String value) {
            span.setAttribute(key, value);
        }

        @Override
        public void recordException(Throwable throwable) {
            span.recordException(throwable);
            span.setStatus(StatusCode.ERROR);
        }
    }
}
