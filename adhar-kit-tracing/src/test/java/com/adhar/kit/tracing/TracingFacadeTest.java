package com.adhar.kit.tracing;

import com.adhar.kit.tracing.api.TracingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.objenesis.ObjenesisStd;

import com.adhar.kit.tracing.otel.OpenTelemetryTracingService;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;

import java.lang.reflect.Field;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link TracingFacade}.
 *
 * <p>The pass-through methods are verified against a mocked delegate; the default
 * OpenTelemetry-backed service is exercised with the SDK's in-memory exporter.</p>
 */
@ExtendWith(MockitoExtension.class)
class TracingFacadeTest {

    @Mock
    private TracingService delegate;

    private TracingFacade facade;

    @BeforeEach
    void setUp() throws Exception {
        facade = new ObjenesisStd().newInstance(TracingFacade.class);
        Field delegateField = TracingFacade.class.getDeclaredField("delegate");
        delegateField.setAccessible(true);
        delegateField.set(facade, delegate);
    }

    @Test
    void spanBuilderDelegates() {
        TracingService.SpanBuilder sb = org.mockito.Mockito.mock(TracingService.SpanBuilder.class);
        when(delegate.spanBuilder("s")).thenReturn(sb);

        assertThat(facade.spanBuilder("s")).isSameAs(sb);
        verify(delegate).spanBuilder("s");
    }

    @Test
    void executeInSpanSupplierDelegates() {
        Supplier<String> op = () -> "x";
        when(delegate.executeInSpan("s", op)).thenReturn("x");

        assertThat(facade.executeInSpan("s", op)).isEqualTo("x");
        verify(delegate).executeInSpan("s", op);
    }

    @Test
    void executeInSpanRunnableDelegates() {
        Runnable op = () -> {};
        facade.executeInSpan("s", op);
        verify(delegate).executeInSpan("s", op);
    }

    @Test
    void getCurrentTraceIdDelegates() {
        when(delegate.getCurrentTraceId()).thenReturn("trace");
        assertThat(facade.getCurrentTraceId()).isEqualTo("trace");
        verify(delegate).getCurrentTraceId();
    }

    @Test
    void getCurrentSpanIdDelegates() {
        when(delegate.getCurrentSpanId()).thenReturn("span");
        assertThat(facade.getCurrentSpanId()).isEqualTo("span");
        verify(delegate).getCurrentSpanId();
    }

    @Test
    void addTagDelegates() {
        facade.addTag("k", "v");
        verify(delegate).addTag("k", "v");
    }

    @Test
    void addEventDelegates() {
        facade.addEvent("e");
        verify(delegate).addEvent("e");
    }

    @Test
    void getInstanceIsASingletonBackedByOpenTelemetry() throws Exception {
        TracingFacade first = TracingFacade.getInstance();
        assertThat(first).isSameAs(TracingFacade.getInstance());
        Field delegateField = TracingFacade.class.getDeclaredField("delegate");
        delegateField.setAccessible(true);
        assertThat(delegateField.get(first)).isInstanceOf(OpenTelemetryTracingService.class);
    }

    @Test
    void anInjectedOpenTelemetryRecordsSpans() {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();
        try (SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
            OpenTelemetry otel = OpenTelemetrySdk.builder().setTracerProvider(provider).build();
            TracingFacade tracing = new TracingFacade(otel);

            String traceId = tracing.executeInSpan("checkout", tracing::getCurrentTraceId);

            assertThat(exporter.getFinishedSpanItems()).singleElement().satisfies(span -> {
                assertThat(span.getName()).isEqualTo("checkout");
                assertThat(span.getTraceId()).isEqualTo(traceId);
                assertThat(span.getInstrumentationScopeInfo().getName())
                        .isEqualTo(OpenTelemetryTracingService.INSTRUMENTATION_SCOPE);
            });
        }
    }

    @Test
    void aFailingOperationMarksTheSpanAndRethrowsTheOriginalException() {
        InMemorySpanExporter exporter = InMemorySpanExporter.create();
        try (SdkTracerProvider provider = SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(exporter)).build()) {
            TracingFacade tracing = new TracingFacade(OpenTelemetrySdk.builder().setTracerProvider(provider).build());
            IllegalStateException boom = new IllegalStateException("boom");

            assertThatThrownBy(() -> tracing.executeInSpan("pay", (Supplier<Object>) () -> { throw boom; }))
                    .isSameAs(boom);
            assertThat(exporter.getFinishedSpanItems()).singleElement()
                    .satisfies(span -> assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR));
        }
    }

    @Test
    void withoutAGlobalOpenTelemetryTheOperationStillRuns() {
        TracingFacade tracing = new TracingFacade(new OpenTelemetryTracingService());
        assertThat(tracing.executeInSpan("noop", () -> "ran")).isEqualTo("ran");
        assertThat(tracing.getCurrentTraceId()).isNull();
    }
}
