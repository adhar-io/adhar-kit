package com.adhar.kit.it.micronaut;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.it.FacadeContract;
import com.adhar.kit.starter.AdharFacade;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micronaut.context.ApplicationContext;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Micronaut application: an {@link ApplicationContext} holding the application's own
 * {@code MeterRegistry} and {@code OpenTelemetry} beans (what micronaut-micrometer and
 * micronaut-tracing-opentelemetry contribute), configured through Micronaut properties. The
 * facade comes from the starter's {@code MicronautAdharFacadeFactory}; nothing is registered by
 * hand.
 */
class MicronautRuntimeTest {

    /** Deliberately NOT added to the global registry: the facade must use the context's bean. */
    private static final SimpleMeterRegistry REGISTRY = new SimpleMeterRegistry();
    private static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
    private static SdkTracerProvider tracerProvider;
    private static ApplicationContext context;

    @BeforeAll
    static void startApplication() {
        FrameworkDetector.resetForTesting();
        tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(SPANS)).build();
        context = ApplicationContext.builder()
                .properties(Map.of("adhar.kit.modules.dapr", "false"))
                .singletons(REGISTRY, OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build())
                .start();
    }

    @AfterAll
    static void stopApplication() {
        context.close();
        tracerProvider.close();
        GlobalOpenTelemetry.resetForTest();
        FrameworkDetector.resetForTesting();
    }

    @Test
    void theContextProvidesTheSingleFacadeAndItReportsMicronaut() {
        AdharFacade injected = context.getBean(AdharFacade.class);
        assertThat(context.getBean(AdharFacade.class)).isSameAs(injected);
        assertThat(FrameworkDetector.declaredFramework()).isEqualTo(Framework.MICRONAUT);
        FacadeContract.assertRuntime(injected, Framework.MICRONAUT);
    }

    @Test
    void everyCoreCapabilityUsesTheContextsBeans() {
        AdharFacade adhar = context.getBean(AdharFacade.class);
        assertThat(Metrics.globalRegistry.getRegistries()).doesNotContain(REGISTRY);
        FacadeContract.assertMetricsRecordInto(adhar, REGISTRY);
        FacadeContract.assertTracedCreatesSpan(adhar, SPANS);
        FacadeContract.assertResilientOpensCircuit(adhar);
        FacadeContract.assertHealthReports(adhar);
        FacadeContract.assertEverydayModules(adhar);
    }

    @Test
    void moduleSwitchesAreReadFromTheMicronautEnvironment() {
        assertThat(System.getProperty("adhar.kit.modules.dapr")).isNull();
        AdharFacade adhar = context.getBean(AdharFacade.class);
        FacadeContract.assertModuleSwitchedOff("dapr", adhar::getDapr);
    }
}
