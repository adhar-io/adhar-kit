package com.adhar.kit.it.helidon.mp;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;

/** The application's own Micrometer registry and OpenTelemetry, as CDI beans. */
@ApplicationScoped
public class ApplicationTelemetry {

    static final SimpleMeterRegistry REGISTRY = new SimpleMeterRegistry();
    static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
    static final SdkTracerProvider TRACER_PROVIDER =
            SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(SPANS)).build();

    @Produces
    @Singleton
    MeterRegistry meterRegistry() {
        return REGISTRY;
    }

    @Produces
    @Singleton
    OpenTelemetry openTelemetry() {
        return OpenTelemetrySdk.builder().setTracerProvider(TRACER_PROVIDER).build();
    }
}
