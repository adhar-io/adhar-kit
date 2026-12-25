package com.adhar.kit.it.plain;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.it.FacadeContract;
import com.adhar.kit.starter.AdharFacade;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A plain {@code main}: the starter on the classpath (bringing Spring Boot and Vert.x jars, as it
 * does for every application) and no framework started. The application sets up Micrometer and
 * OpenTelemetry the framework-neutral way: a registry added to the global registry and
 * {@code GlobalOpenTelemetry}.
 */
class PlainJavaRuntimeTest {

    private static final SimpleMeterRegistry REGISTRY = new SimpleMeterRegistry();
    private static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
    private static SdkTracerProvider tracerProvider;

    @BeforeAll
    static void startApplication() {
        System.setProperty("adhar.kit.modules.dapr", "false");
        Metrics.addRegistry(REGISTRY);
        tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(SPANS)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build());
    }

    @AfterAll
    static void stopApplication() {
        System.clearProperty("adhar.kit.modules.dapr");
        Metrics.removeRegistry(REGISTRY);
        GlobalOpenTelemetry.resetForTest();
        tracerProvider.close();
    }

    @Test
    void theStartersSpringAndVertxJarsDoNotMakeThisASpringOrVertxApplication() throws Exception {
        assertThat(Class.forName("org.springframework.boot.SpringApplication")).isNotNull();
        assertThat(Class.forName("io.vertx.core.Vertx")).isNotNull();
        FacadeContract.assertRuntime(AdharFacade.getInstance(), Framework.OTHER);
    }

    @Test
    void everyCoreCapabilityWorksWithoutAContainer() {
        AdharFacade adhar = AdharFacade.getInstance();
        FacadeContract.assertMetricsRecordInto(adhar, REGISTRY);
        FacadeContract.assertTracedCreatesSpan(adhar, SPANS);
        FacadeContract.assertResilientOpensCircuit(adhar);
        FacadeContract.assertHealthReports(adhar);
        FacadeContract.assertEverydayModules(adhar);
    }

    /**
     * The starter's classpath carries Jandex 3 only. rewrite-core asks for gizmo 1.0.11, whose
     * org.jboss:jandex 2.4.2 holds the same packages as Jandex 3 under another coordinate and
     * broke Helidon MP's Weld at startup (NoSuchMethodError ClassInfo.annotationsMap()).
     */
    @Test
    void theStarterBringsJandex3AndNotTheOldJandexCoordinate() throws Exception {
        assertThat(getClass().getClassLoader().getResources("META-INF/maven/org.jboss/jandex/pom.properties")
                .hasMoreElements()).as("org.jboss:jandex on the classpath").isFalse();
        assertThat(Class.forName("org.jboss.jandex.ClassInfo").getMethod("annotationsMap")).isNotNull();
    }

    @Test
    void moduleSwitchesAreReadFromSystemProperties() {
        FacadeContract.assertModuleSwitchedOff("dapr", () -> AdharFacade.getInstance().getDapr());
    }
}
