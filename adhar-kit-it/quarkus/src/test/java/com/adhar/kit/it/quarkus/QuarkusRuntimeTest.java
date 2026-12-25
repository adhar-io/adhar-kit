package com.adhar.kit.it.quarkus;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.commons.framework.FrameworkDetector;
import com.adhar.kit.it.FacadeContract;
import com.adhar.kit.starter.AdharFacade;
import io.micrometer.core.instrument.Metrics;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A Quarkus application ({@code @QuarkusTest} builds and starts it): the facade is injected from
 * the starter's {@code CdiAdharFacadeProducer}, which ArC discovers through the starter's
 * {@code beans.xml}, and uses the application's own {@code MeterRegistry} / {@code OpenTelemetry}
 * beans.
 */
@QuarkusTest
class QuarkusRuntimeTest {

    @Inject
    AdharFacade adhar;

    @Inject
    OrderService orders;

    @Test
    void arcInjectsTheSingleFacadeAndItReportsQuarkus() {
        assertThat(orders.adhar()).isSameAs(adhar);
        assertThat(FrameworkDetector.declaredFramework()).isEqualTo(Framework.QUARKUS);
        FacadeContract.assertRuntime(adhar, Framework.QUARKUS);
    }

    @Test
    void anInjectedServiceIsTracedAndTimedThroughTheContainersBeans() {
        assertThat(orders.place("3")).isEqualTo("placed 3");
        assertThat(ApplicationTelemetry.SPANS.getFinishedSpanItems())
                .anyMatch(span -> span.getName().equals("quarkus.place-order"));
        assertThat(ApplicationTelemetry.REGISTRY.find("quarkus.place-order").timer()).isNotNull();
    }

    @Test
    void everyCoreCapabilityUsesTheContainersBeans() {
        assertThat(Metrics.globalRegistry.getRegistries()).doesNotContain(ApplicationTelemetry.REGISTRY);
        FacadeContract.assertMetricsRecordInto(adhar, ApplicationTelemetry.REGISTRY);
        FacadeContract.assertTracedCreatesSpan(adhar, ApplicationTelemetry.SPANS);
        FacadeContract.assertResilientOpensCircuit(adhar);
        FacadeContract.assertHealthReports(adhar);
        FacadeContract.assertEverydayModules(adhar);
    }

    @Test
    void moduleSwitchesAreReadFromApplicationProperties() {
        assertThat(System.getProperty("adhar.kit.modules.dapr")).isNull();
        FacadeContract.assertModuleSwitchedOff("dapr", adhar::getDapr);
    }
}
