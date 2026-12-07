package com.adhar.kit.tracing.config;

import com.adhar.kit.tracing.async.TraceContextTaskDecorator;
import com.adhar.kit.tracing.aspect.TracingAspect;
import com.adhar.kit.tracing.metrics.SpanMetricsProcessor;
import com.adhar.kit.tracing.properties.AdharTracingProperties;
import com.adhar.kit.tracing.util.AdharTracing;
import com.adhar.kit.tracing.web.TraceContextMdcFilter;
import com.adhar.kit.tracing.web.TracingServerSpanFilter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import io.opentelemetry.api.OpenTelemetry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Tests for {@link AdharTracingAutoConfiguration}.
 */
class AdharTracingAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AdharTracingAutoConfiguration.class));

    @Test
    void testAutoConfigurationEnabled() {
        contextRunner
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    // Verify that the auto-configuration is loaded
                    assertThat(context).hasSingleBean(AdharTracingAutoConfiguration.class);

                    // Verify that the properties bean is created
                    assertThat(context).hasSingleBean(AdharTracingProperties.class);

                    // Verify that OpenTelemetry SDK is created
                    assertThat(context).hasSingleBean(OpenTelemetry.class);

                    // Verify that the tracer is created
                    assertThat(context).hasSingleBean(Tracer.class);

                    // Verify that the tracing aspect is created
                    assertThat(context).hasSingleBean(TracingAspect.class);

                    // Verify that consolidated tracing utility is created
                    assertThat(context).hasSingleBean(AdharTracing.class);
                });
    }

    @Test
    void testAutoConfigurationDisabled() {
        contextRunner
                .withPropertyValues("adhar.tracing.enabled=false")
                .run(context -> {
                    // Verify that the auto-configuration is not loaded
                    assertThat(context).doesNotHaveBean(AdharTracingAutoConfiguration.class);

                    // Verify that the beans are not created
                    assertThat(context).doesNotHaveBean(OpenTelemetry.class);
                    assertThat(context).doesNotHaveBean(Tracer.class);
                    assertThat(context).doesNotHaveBean(TracingAspect.class);
                    assertThat(context).doesNotHaveBean(AdharTracing.class);
                });
    }

    @Test
    void testOpenTelemetryConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.open-telemetry.enabled=true",
                        "adhar.tracing.open-telemetry.endpoint=http://test-otel:4317",
                        "adhar.tracing.sampling.probability=0.5"
                )
                .run(context -> {
                    // Verify OpenTelemetry configuration
                    assertThat(context).hasSingleBean(OpenTelemetry.class);

                    // Verify properties are loaded correctly
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getOpenTelemetry().isEnabled()).isTrue();
                    assertThat(properties.getOpenTelemetry().getEndpoint()).isEqualTo("http://test-otel:4317");
                    assertThat(properties.getSampling().getProbability()).isEqualTo(0.5);
                });
    }

    @Test
    void testZipkinConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.zipkin.enabled=true",
                        "adhar.tracing.zipkin.base-url=http://test-zipkin:9411"
                )
                .run(context -> {
                    // Verify configuration is loaded
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getZipkin().isEnabled()).isTrue();
                    assertThat(properties.getZipkin().getBaseUrl()).isEqualTo("http://test-zipkin:9411");
                });
    }

    /**
     * The Zipkin exporter is pinned to its final release (1.64.0) while the SDK moves on with
     * Spring Boot; prove it still links and delivers a span against the current SDK.
     */
    @Test
    void zipkinExporterDeliversSpans() throws Exception {
        java.util.List<String> bodies = new java.util.concurrent.CopyOnWriteArrayList<>();
        com.sun.net.httpserver.HttpServer zipkin =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        zipkin.createContext("/api/v2/spans", exchange -> {
            java.io.InputStream body = exchange.getRequestBody();
            if ("gzip".equalsIgnoreCase(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
                body = new java.util.zip.GZIPInputStream(body); // the exporter compresses by default
            }
            bodies.add(new String(body.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(202, -1);
            exchange.close();
        });
        zipkin.start();
        try {
            contextRunner
                    .withPropertyValues(
                            "adhar.tracing.enabled=true",
                            "adhar.tracing.open-telemetry.enabled=false",
                            "adhar.tracing.sampling.probability=1.0",
                            "adhar.tracing.zipkin.enabled=true",
                            "adhar.tracing.zipkin.base-url=http://127.0.0.1:" + zipkin.getAddress().getPort())
                    .run(context -> {
                        assertThat(context).hasNotFailed();
                        io.opentelemetry.sdk.OpenTelemetrySdk sdk =
                                (io.opentelemetry.sdk.OpenTelemetrySdk) context.getBean(OpenTelemetry.class);
                        sdk.getTracer("zipkin-test").spanBuilder("zipkin-export-check").startSpan().end();
                        assertThat(sdk.getSdkTracerProvider().forceFlush()
                                .join(10, java.util.concurrent.TimeUnit.SECONDS).isSuccess()).isTrue();
                    });
        } finally {
            zipkin.stop(0);
        }
        assertThat(bodies).anySatisfy(body -> assertThat(body).contains("zipkin-export-check"));
    }

    @Test
    void testJaegerConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.jaeger.enabled=true",
                        "adhar.tracing.jaeger.grpc-endpoint=http://test-jaeger:14250"
                )
                .run(context -> {
                    // Verify configuration is loaded
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getJaeger().isEnabled()).isTrue();
                    assertThat(properties.getJaeger().getGrpcEndpoint()).isEqualTo("http://test-jaeger:14250");
                });
    }

    @Test
    void testSamplingConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.sampling.probability=1.0",
                        "adhar.tracing.sampling.rate-limit=500"
                )
                .run(context -> {
                    // Verify sampling configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getSampling().getProbability()).isEqualTo(1.0);
                    assertThat(properties.getSampling().getRateLimit()).isEqualTo(500);
                });
    }

    @Test
    void testPropagationConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.propagation.type=b3",
                        "adhar.tracing.propagation.b3-single-header=true"
                )
                .run(context -> {
                    // Verify propagation configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getPropagation().getType()).isEqualTo("b3");
                    assertThat(properties.getPropagation().isB3SingleHeader()).isTrue();
                });
    }

    @Test
    void testResourceConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.resource.service-name=test-service",
                        "adhar.tracing.resource.service-version=1.2.3",
                        "adhar.tracing.resource.service-namespace=production",
                        "spring.application.name=tracing-test-app"
                )
                .run(context -> {
                    // Verify resource configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getResource().getServiceName()).isEqualTo("test-service");
                    assertThat(properties.getResource().getServiceVersion()).isEqualTo("1.2.3");
                    assertThat(properties.getResource().getServiceNamespace()).isEqualTo("production");
                });
    }

    @Test
    void testWebTracingConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.web.enabled=true",
                        "adhar.tracing.web.trace-http-clients=false",
                        "adhar.tracing.web.include-request-headers=true"
                )
                .run(context -> {
                    // Verify controller tracing configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getWeb().isEnabled()).isTrue();
                    assertThat(properties.getWeb().isTraceHttpClients()).isFalse();
                    assertThat(properties.getWeb().isIncludeRequestHeaders()).isTrue();
                });
    }

    @Test
    void testDatabaseTracingConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.database.enabled=true",
                        "adhar.tracing.database.include-sql-statements=false",
                        "adhar.tracing.database.max-sql-length=500"
                )
                .run(context -> {
                    // Verify database tracing configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getDatabase().isEnabled()).isTrue();
                    assertThat(properties.getDatabase().isIncludeSqlStatements()).isFalse();
                    assertThat(properties.getDatabase().getMaxSqlLength()).isEqualTo(500);
                });
    }

    @Test
    void testMessagingTracingConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.messaging.enabled=true",
                        "adhar.tracing.messaging.trace-kafka=false",
                        "adhar.tracing.messaging.include-payloads=true"
                )
                .run(context -> {
                    // Verify messaging tracing configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getMessaging().isEnabled()).isTrue();
                    assertThat(properties.getMessaging().isTraceKafka()).isFalse();
                    assertThat(properties.getMessaging().isIncludePayloads()).isTrue();
                });
    }

    @Test
    void testBaggageConfiguration() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.baggage.enabled=true",
                        "adhar.tracing.baggage.max-entries=50",
                        "adhar.tracing.baggage.max-value-length=500"
                )
                .run(context -> {
                    // Verify baggage configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getBaggage().isEnabled()).isTrue();
                    assertThat(properties.getBaggage().getMaxEntries()).isEqualTo(50);
                    assertThat(properties.getBaggage().getMaxValueLength()).isEqualTo(500);
                });
    }

    @Test
    void testWithoutTracerClass() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(Tracer.class))
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    // Verify that auto-configuration doesn't load without Tracer class
                    assertThat(context).doesNotHaveBean(AdharTracingAutoConfiguration.class);
                });
    }

    @Test
    void testMinimalConfiguration() {
        contextRunner
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    // Even with minimal config, basic functionality should work
                    assertThat(context).hasSingleBean(AdharTracingAutoConfiguration.class);
                    assertThat(context).hasSingleBean(AdharTracingProperties.class);
                    assertThat(context).hasSingleBean(OpenTelemetry.class);
                    assertThat(context).hasSingleBean(Tracer.class);

                    // Verify defaults
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.isEnabled()).isTrue();
                    assertThat(properties.getOpenTelemetry().isEnabled()).isTrue();
                    assertThat(properties.getZipkin().isEnabled()).isFalse();
                    assertThat(properties.getJaeger().isEnabled()).isFalse();
                    assertThat(properties.getSampling().getProbability()).isEqualTo(1.0);
                });
    }

    @Test
    void testAllExportersEnabled() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.open-telemetry.enabled=true",
                        "adhar.tracing.zipkin.enabled=true",
                        "adhar.tracing.jaeger.enabled=true"
                )
                .run(context -> {
                    // Verify all exporters can be enabled simultaneously
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getOpenTelemetry().isEnabled()).isTrue();
                    assertThat(properties.getZipkin().isEnabled()).isTrue();
                    assertThat(properties.getJaeger().isEnabled()).isTrue();

                    // Verify beans are created
                    assertThat(context).hasSingleBean(OpenTelemetry.class);
                    assertThat(context).hasSingleBean(Tracer.class);
                });
    }

    @Test
    void testCustomTags() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.tags.environment=test",
                        "adhar.tracing.tags.version=1.0.0",
                        "adhar.tracing.tags.team=platform"
                )
                .run(context -> {
                    // Verify custom tags configuration
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getTags()).hasSize(3);
                    assertThat(properties.getTags()).containsEntry("environment", "test");
                    assertThat(properties.getTags()).containsEntry("version", "1.0.0");
                    assertThat(properties.getTags()).containsEntry("team", "platform");
                });
    }

    @Test
    void testTaskDecoratorBeanIsRegistered() {
        contextRunner
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(TraceContextTaskDecorator.class));
    }

    @Test
    void testMdcFilterIsRegisteredByDefault() {
        contextRunner
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).getBeanNames(FilterRegistrationBean.class).isNotEmpty();
                    assertThat(context).hasBean("traceContextMdcFilterRegistration");
                });
    }

    @Test
    void testMdcFilterCanBeDisabledViaProperty() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.web.mdc-enabled=false"
                )
                .run(context -> assertThat(context).doesNotHaveBean("traceContextMdcFilterRegistration"));
    }

    @Test
    void testMdcFilterNotRegisteredWithoutServletFilterClass() {
        contextRunner
                .withClassLoader(new FilteredClassLoader("jakarta.servlet.Filter"))
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    // The rest of the auto-configuration must still load fine.
                    assertThat(context).hasSingleBean(Tracer.class);
                    assertThat(context).hasSingleBean(AdharTracing.class);
                    assertThat(context).doesNotHaveBean("traceContextMdcFilterRegistration");
                });
    }

    @Test
    void testRealBaggagePropagatesEndToEndThroughWiredTracer() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        // No collector runs here: an exporter would make closing the
                        // context wait out its export timeout (~9 s per test).
                        "adhar.tracing.open-telemetry.enabled=false",
                        "adhar.tracing.baggage.enabled=true"
                )
                .run(context -> {
                    Tracer tracer = context.getBean(Tracer.class);
                    AdharTracing adharTracing = context.getBean(AdharTracing.class);

                    // Baggage requires an active trace context in the underlying OTel bridge.
                    var span = tracer.nextSpan().name("test").start();
                    try (var scope = tracer.withSpan(span)) {
                        adharTracing.setBaggage("tenant.id", "acme");

                        assertThat(adharTracing.getBaggage("tenant.id")).isEqualTo("acme");

                        Map<String, String> headers = new HashMap<>();
                        adharTracing.injectBaggageIntoHeaders(headers);
                        assertThat(headers).containsEntry("baggage", "tenant.id=acme");
                    } finally {
                        span.end();
                    }
                });
    }

    @Test
    void testServerSpanFilterRegisteredByDefault() {
        contextRunner
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).hasBean("tracingServerSpanFilterRegistration");
                    @SuppressWarnings("unchecked")
                    FilterRegistrationBean<TracingServerSpanFilter> reg =
                            (FilterRegistrationBean<TracingServerSpanFilter>) context.getBean("tracingServerSpanFilterRegistration");
                    // No known instrumentation on the classpath by default -> filter enabled.
                    assertThat(reg.isEnabled()).isTrue();
                    assertThat(reg.getFilter()).isInstanceOf(TracingServerSpanFilter.class);
                });
    }

    @Test
    void testServerSpanFilterCanBeDisabledViaProperty() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.web.server-spans-enabled=false"
                )
                .run(context -> assertThat(context).doesNotHaveBean("tracingServerSpanFilterRegistration"));
    }

    @Test
    void testServerSpanFilterDisabledWhenExistingInstrumentationDetected() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.web.detect-existing-instrumentation=true",
                        // A class guaranteed to be present, standing in for a framework instrumentation.
                        "adhar.tracing.web.instrumentation-detection-classes=java.lang.String"
                )
                .run(context -> {
                    assertThat(context).hasBean("tracingServerSpanFilterRegistration");
                    @SuppressWarnings("unchecked")
                    FilterRegistrationBean<TracingServerSpanFilter> reg =
                            (FilterRegistrationBean<TracingServerSpanFilter>) context.getBean("tracingServerSpanFilterRegistration");
                    assertThat(reg.isEnabled()).isFalse();
                });
    }

    @Test
    void testServerSpanFilterNotRegisteredWithoutServletFilterClass() {
        contextRunner
                .withClassLoader(new FilteredClassLoader("jakarta.servlet.Filter"))
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(Tracer.class);
                    assertThat(context).doesNotHaveBean("tracingServerSpanFilterRegistration");
                });
    }

    @Test
    void testSpanMetricsProcessorRegisteredWhenMeterRegistryPresent() {
        contextRunner
                .withBean(SimpleMeterRegistry.class)
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> assertThat(context).hasSingleBean(SpanMetricsProcessor.class));
    }

    @Test
    void testSpanMetricsProcessorDisabledViaProperty() {
        contextRunner
                .withBean(SimpleMeterRegistry.class)
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.metrics.enabled=false"
                )
                .run(context -> assertThat(context).doesNotHaveBean(SpanMetricsProcessor.class));
    }

    @Test
    void testSpanMetricsProcessorAbsentWithoutMeterRegistry() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(MeterRegistry.class))
                .withPropertyValues("adhar.tracing.enabled=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenTelemetry.class);
                    assertThat(context).doesNotHaveBean(SpanMetricsProcessor.class);
                });
    }

    @Test
    void testTailSamplingModeLoadsContext() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        "adhar.tracing.sampling.mode=tail",
                        "adhar.tracing.sampling.tail.hold-window-ms=0",
                        "adhar.tracing.sampling.tail.keep-rate=0.5"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(OpenTelemetry.class);
                    AdharTracingProperties properties = context.getBean(AdharTracingProperties.class);
                    assertThat(properties.getSampling().getMode()).isEqualTo("tail");
                    assertThat(properties.getSampling().getTail().getKeepRate()).isEqualTo(0.5);
                });
    }

    @Test
    void testBaggageDisabledYieldsNoOpBaggageManager() {
        contextRunner
                .withPropertyValues(
                        "adhar.tracing.enabled=true",
                        // No collector runs here: an exporter would make closing the
                        // context wait out its export timeout (~9 s per test).
                        "adhar.tracing.open-telemetry.enabled=false",
                        "adhar.tracing.baggage.enabled=false"
                )
                .run(context -> {
                    Tracer tracer = context.getBean(Tracer.class);
                    AdharTracing adharTracing = context.getBean(AdharTracing.class);

                    var span = tracer.nextSpan().name("test").start();
                    try (var scope = tracer.withSpan(span)) {
                        adharTracing.setBaggage("tenant.id", "acme");
                        assertThat(adharTracing.getBaggage("tenant.id")).isNull();
                    } finally {
                        span.end();
                    }
                });
    }
}
