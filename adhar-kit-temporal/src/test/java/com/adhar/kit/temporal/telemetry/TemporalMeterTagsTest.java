package com.adhar.kit.temporal.telemetry;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The SDK's meters carry the labels the DurableWorker's verification and alerts select on. */
class TemporalMeterTagsTest {

    @Test
    void temporalMetersAreTaggedAndOthersAreNot() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.config().meterFilter(new TemporalMeterTags("orders", "dev", "dev"));

        registry.counter("temporal_worker_task_slots_available", Tags.of("worker_type", "WorkflowWorker")).increment();
        registry.counter("http_requests").increment();
        Meter temporal = registry.find("temporal_worker_task_slots_available").meter();

        assertThat(temporal).isNotNull();
        assertThat(temporal.getId().getTag("application")).isEqualTo("orders");
        assertThat(temporal.getId().getTag("environment")).isEqualTo("dev");
        assertThat(temporal.getId().getTag("temporal_namespace")).isEqualTo("dev");
        assertThat(registry.find("http_requests").meter().getId().getTag("temporal_namespace")).isNull();
    }

    @Test
    void aTagTheMeterAlreadyCarriesIsKept() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        registry.config().meterFilter(new TemporalMeterTags("orders", null, "dev"));

        registry.counter("temporal_request", "application", "from-kit-metrics").increment();

        Meter m = registry.find("temporal_request").meter();
        assertThat(m.getId().getTag("application")).isEqualTo("from-kit-metrics");
        assertThat(m.getId().getTag("environment")).isNull();
    }
}
