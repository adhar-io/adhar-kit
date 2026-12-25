package com.adhar.kit.it.helidon.mp;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.it.FacadeContract;
import com.adhar.kit.starter.AdharFacade;
import io.helidon.microprofile.cdi.HelidonContainer;
import io.micrometer.core.instrument.Metrics;
import jakarta.enterprise.inject.se.SeContainer;
import jakarta.enterprise.inject.spi.CDI;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Helidon MP application: Helidon's CDI container started the way {@code io.helidon.microprofile.cdi.Main}
 * starts it, with the facade injected from the starter's {@code CdiAdharFacadeProducer} and the
 * application's own {@code MeterRegistry} / {@code OpenTelemetry} beans.
 */
class HelidonMpRuntimeTest {

    private static SeContainer container;

    @BeforeAll
    static void startApplication() {
        FrameworkDetector.resetForTesting();
        container = HelidonContainer.instance().start();
    }

    @AfterAll
    static void stopApplication() {
        container.close();
        ApplicationTelemetry.TRACER_PROVIDER.close();
        FrameworkDetector.resetForTesting();
    }

    private static <T> T bean(Class<T> type) {
        return CDI.current().select(type).get();
    }

    @Test
    void theContainerInjectsTheSingleFacadeAndItReportsHelidon() {
        AdharFacade injected = bean(OrderService.class).adhar();
        assertThat(bean(AdharFacade.class)).isSameAs(injected);
        assertThat(FrameworkDetector.declaredFramework()).isEqualTo(Framework.HELIDON);
        FacadeContract.assertRuntime(injected, Framework.HELIDON);
    }

    @Test
    void anInjectedServiceIsTracedAndTimedThroughTheContainersBeans() {
        assertThat(bean(OrderService.class).place("9")).isEqualTo("placed 9");
        assertThat(ApplicationTelemetry.SPANS.getFinishedSpanItems())
                .anyMatch(span -> span.getName().equals("helidon-mp.place-order"));
        assertThat(ApplicationTelemetry.REGISTRY.find("helidon-mp.place-order").timer()).isNotNull();
    }

    @Test
    void everyCoreCapabilityUsesTheContainersBeans() {
        AdharFacade adhar = bean(AdharFacade.class);
        assertThat(Metrics.globalRegistry.getRegistries()).doesNotContain(ApplicationTelemetry.REGISTRY);
        FacadeContract.assertMetricsRecordInto(adhar, ApplicationTelemetry.REGISTRY);
        FacadeContract.assertTracedCreatesSpan(adhar, ApplicationTelemetry.SPANS);
        FacadeContract.assertResilientOpensCircuit(adhar);
        FacadeContract.assertHealthReports(adhar);
        FacadeContract.assertEverydayModules(adhar);
    }

    @Test
    void theServerServesTheResourceAndTheOpenApiDocumentCarriesTheKitSettings() throws Exception {
        int port = bean(io.helidon.microprofile.server.ServerCdiExtension.class).port();
        try (java.net.http.HttpClient client = java.net.http.HttpClient.newHttpClient()) {
            java.net.http.HttpResponse<String> orders = client.send(java.net.http.HttpRequest.newBuilder(
                    java.net.URI.create("http://localhost:" + port + "/orders/4")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(orders.body()).isEqualTo("placed 4");

            java.net.http.HttpResponse<String> openapi = client.send(java.net.http.HttpRequest.newBuilder(
                    java.net.URI.create("http://localhost:" + port + "/openapi")).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            assertThat(openapi.statusCode()).isEqualTo(200);
            // Helidon documents the JAX-RS paths from a Jandex index of the application
            // (jandex-maven-plugin), which this test module does not build; the kit's part is the
            // info and security its filter adds.
            assertThat(openapi.body()).contains("title: Order Service API")
                    .contains("bearerAuth").contains("bearerFormat: JWT").contains("- bearerAuth: []");
        }
    }

    @Test
    void moduleSwitchesAreReadFromMicroProfileConfig() {
        assertThat(System.getProperty("adhar.kit.modules.dapr")).isNull();
        FacadeContract.assertModuleSwitchedOff("dapr", bean(AdharFacade.class)::getDapr);
    }
}
