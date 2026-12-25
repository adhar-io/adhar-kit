package com.adhar.kit.it;

import com.adhar.kit.commons.framework.Framework;
import com.adhar.kit.health.api.HealthService.HealthStatus;
import com.adhar.kit.resilience.api.CircuitBreakerService;
import com.adhar.kit.starter.AdharFacade;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What every runtime must give an application that uses {@code adhar-kit-starter}. Each runtime
 * integration test starts its framework, obtains the facade the way an application on that
 * framework would, and runs these checks against it.
 */
public final class FacadeContract {

    private FacadeContract() {
    }

    private static String unique(String prefix) {
        return prefix + "." + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * The facade the runtime handed over is the process-wide instance, and it reports the
     * framework that is running.
     */
    public static void assertRuntime(AdharFacade facade, Framework expected) {
        assertThat(facade).isSameAs(AdharFacade.getInstance());
        assertThat(facade.currentFramework()).isEqualTo(expected);
        assertThat(facade.getModuleInfo()).contains(expected.toString());
    }

    /** {@code count} and {@code traced} record into the given registry. */
    public static void assertMetricsRecordInto(AdharFacade facade, MeterRegistry registry) {
        String counter = unique("adhar.it.orders");
        facade.count(counter, "outcome", "ok");
        facade.count(counter, "outcome", "ok");
        Counter recorded = registry.find(counter).tag("outcome", "ok").counter();
        assertThat(recorded).as("counter %s in %s", counter, registry).isNotNull();
        assertThat(recorded.count()).isEqualTo(2.0);

        String timed = unique("adhar.it.timed");
        assertThat(facade.traced(timed, () -> "done")).isEqualTo("done");
        Timer timer = registry.find(timed).timer();
        assertThat(timer).as("timer %s", timed).isNotNull();
        assertThat(timer.count()).isEqualTo(1L);
    }

    /** {@code traced} creates a span, current while the operation runs, that reaches the exporter. */
    public static void assertTracedCreatesSpan(AdharFacade facade, InMemorySpanExporter exporter) {
        String operation = unique("adhar.it.span");
        String traceId = facade.traced(operation, () -> facade.getTracing().getCurrentTraceId());
        assertThat(traceId).as("trace id inside traced(...)").isNotNull().hasSize(32);
        assertThat(exporter.getFinishedSpanItems())
                .filteredOn(span -> span.getName().equals(operation))
                .singleElement()
                .extracting(SpanData::getTraceId)
                .isEqualTo(traceId);
    }

    /**
     * Repeated failures open the circuit; an open circuit answers {@code resilient} and
     * {@code safe} with the fallback without running the operation.
     */
    public static void assertResilientOpensCircuit(AdharFacade facade) {
        String name = unique("adhar-it-payments");
        Supplier<String> failing = () -> {
            throw new IllegalStateException("downstream unavailable");
        };
        for (int i = 0; i < 1000 && facade.getResilience().getState(name) != CircuitBreakerService.State.OPEN; i++) {
            assertThatThrownBy(() -> facade.resilient(name, failing)).isInstanceOf(IllegalStateException.class);
        }
        assertThat(facade.getResilience().getState(name)).isEqualTo(CircuitBreakerService.State.OPEN);

        AtomicInteger calls = new AtomicInteger();
        assertThat(facade.resilient(name, () -> "live" + calls.incrementAndGet(), () -> "fallback"))
                .isEqualTo("fallback");
        assertThat(facade.safe(name, () -> "live" + calls.incrementAndGet(), () -> "fallback"))
                .isEqualTo("fallback");
        assertThat(calls).hasValue(0);
    }

    /** Health checks registered through the facade decide {@code isHealthy()}. */
    public static void assertHealthReports(AdharFacade facade) {
        String up = unique("adhar-it-up");
        String down = unique("adhar-it-down");
        facade.getHealth().registerHealthCheck(up, () -> HealthStatus.UP);
        try {
            assertThat(facade.isHealthy()).isTrue();
            facade.getHealth().registerHealthCheck(down, () -> HealthStatus.DOWN);
            assertThat(facade.isHealthy()).isFalse();
            assertThat((Map<String, ?>) facade.healthDetails()).containsKeys(up, down);
        } finally {
            facade.getHealth().unregisterHealthCheck(up);
            facade.getHealth().unregisterHealthCheck(down);
        }
    }

    /** Logging, cache, configuration and utilities work without any framework support. */
    public static void assertEverydayModules(AdharFacade facade) {
        facade.logInfo("adhar-kit runtime contract on {}", facade.currentFramework());

        String cache = unique("adhar-it-cache");
        AtomicInteger loads = new AtomicInteger();
        Supplier<String> loader = () -> "value-" + loads.incrementAndGet();
        assertThat(facade.cached(cache, "key", String.class, loader)).isEqualTo("value-1");
        assertThat(facade.cached(cache, "key", String.class, loader)).isEqualTo("value-1");
        assertThat(loads).hasValue(1);

        assertThat(facade.config(unique("adhar.it.absent"), "fallback")).isEqualTo("fallback");
        assertThat(facade.configInt(unique("adhar.it.absent"), 7)).isEqualTo(7);

        assertThat(UUID.fromString(facade.uuid())).isNotNull();
        assertThat(facade.fromJson(facade.toJson(Map.of("k", "v")), Map.class)).containsEntry("k", "v");
    }

    /** A module switched off in the runtime's own configuration is not reachable. */
    public static void assertModuleSwitchedOff(String module, Runnable access) {
        assertThatThrownBy(access::run)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'" + module + "' is disabled");
    }
}
