package com.adhar.kit.temporal.telemetry;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;

import java.util.ArrayList;
import java.util.List;

/**
 * Tags the Temporal SDK's meters ({@code temporal_*}, reported through the starter's Micrometer scope)
 * with {@code application}, {@code environment} and {@code temporal_namespace}, where a meter does not
 * already carry them. The DurableWorker's verification and alerts select on {@code application} (design
 * 0029 §10.4); adhar-kit-metrics tags every meter the same way, and a tag already present is kept, so the
 * two never disagree.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class TemporalMeterTags implements MeterFilter {

    private final List<Tag> tags;

    /**
     * @param application       the application
     * @param environment       the environment
     * @param temporalNamespace the Temporal namespace
     */
    public TemporalMeterTags(String application, String environment, String temporalNamespace) {
        List<Tag> list = new ArrayList<>();
        add(list, "application", application);
        add(list, "environment", environment);
        add(list, "temporal_namespace", temporalNamespace);
        this.tags = List.copyOf(list);
    }

    @Override
    public Meter.Id map(Meter.Id id) {
        if (!id.getName().startsWith("temporal")) {
            return id;
        }
        List<Tag> missing = new ArrayList<>();
        for (Tag tag : tags) {
            if (id.getTag(tag.getKey()) == null) {
                missing.add(tag);
            }
        }
        return missing.isEmpty() ? id : id.withTags(missing);
    }

    private static void add(List<Tag> list, String key, String value) {
        if (value != null && !value.isBlank()) {
            list.add(Tag.of(key, value));
        }
    }
}
