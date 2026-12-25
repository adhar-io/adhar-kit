package com.adhar.kit.it.helidon.se;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.it.FacadeContract;
import com.adhar.kit.starter.AdharFacade;
import com.adhar.kit.starter.helidon.HelidonSeBootstrap;
import io.helidon.webserver.WebServer;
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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Helidon SE application: a {@link WebServer} started programmatically whose routes use the
 * facade from {@link HelidonSeBootstrap#adhar()}. Helidon SE metrics are not Micrometer, so the
 * application adds a Micrometer registry to the global one; spans go to {@code GlobalOpenTelemetry}.
 */
class HelidonSeRuntimeTest {

    private static final SimpleMeterRegistry REGISTRY = new SimpleMeterRegistry();
    private static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();
    private static SdkTracerProvider tracerProvider;
    private static AdharFacade adhar;
    private static WebServer server;

    @BeforeAll
    static void startApplication() {
        FrameworkDetector.resetForTesting();
        System.setProperty("adhar.kit.modules.dapr", "false");
        Metrics.addRegistry(REGISTRY);
        tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(SPANS)).build();
        GlobalOpenTelemetry.set(OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build());

        adhar = HelidonSeBootstrap.adhar();
        server = WebServer.builder()
                .port(0)
                .routing(routing -> routing
                        .get("/orders/{id}", (req, res) -> res.send(
                                adhar.traced("helidon.get-order", () -> "order " + req.path().pathParameters().get("id"))))
                        .get("/health", (req, res) -> res.send(adhar.isHealthy() ? "UP" : "DOWN")))
                .build()
                .start();
    }

    @AfterAll
    static void stopApplication() {
        server.stop();
        System.clearProperty("adhar.kit.modules.dapr");
        Metrics.removeRegistry(REGISTRY);
        GlobalOpenTelemetry.resetForTest();
        tracerProvider.close();
        FrameworkDetector.resetForTesting();
    }

    private static String get(String path) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + server.port() + path)).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            return response.body();
        }
    }

    @Test
    void theBootstrapHandsOverTheSingleFacadeAndDeclaresHelidon() {
        assertThat(server.isRunning()).isTrue();
        assertThat(FrameworkDetector.declaredFramework()).isEqualTo(Framework.HELIDON);
        FacadeContract.assertRuntime(adhar, Framework.HELIDON);
    }

    @Test
    void requestsHandledByTheWebServerAreTracedAndTimed() throws Exception {
        assertThat(get("/orders/7")).isEqualTo("order 7");
        assertThat(get("/health")).isEqualTo("UP");
        assertThat(SPANS.getFinishedSpanItems()).anyMatch(span -> span.getName().equals("helidon.get-order"));
        assertThat(REGISTRY.find("helidon.get-order").timer()).isNotNull();
    }

    @Test
    void everyCoreCapabilityWorks() {
        FacadeContract.assertMetricsRecordInto(adhar, REGISTRY);
        FacadeContract.assertTracedCreatesSpan(adhar, SPANS);
        FacadeContract.assertResilientOpensCircuit(adhar);
        FacadeContract.assertHealthReports(adhar);
        FacadeContract.assertEverydayModules(adhar);
        FacadeContract.assertModuleSwitchedOff("dapr", adhar::getDapr);
    }
}
