package com.adhar.kit.batch.lineage;

import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.scope.context.StepContext;
import org.springframework.batch.core.scope.context.StepSynchronizationManager;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.ListableStepLocator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which datasets each of the kit's readers, writers and steps touches: the inputs and outputs of
 * a run's lineage events (design 0025 §5.11, D11). The kit's builders record what they build
 * ({@link #input}, {@link #output}); {@code AdharSteps} and {@code RemoteChunking} record which
 * reader and writer a step uses ({@link #step}).
 *
 * <p>A {@code @StepScope} reader is built inside its step, after the step itself was built
 * around a proxy, so a dataset recorded while a step runs is also recorded against that run's
 * job execution. Nothing here needs OpenLineage on the class path, and components are held
 * weakly: an application without lineage pays a map entry per reader and writer.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public final class LineageDatasets {

    private static final Map<Object, Datasets> COMPONENTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Object, Datasets> STEPS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<Long, Datasets> RUNS = new ConcurrentHashMap<>();

    private LineageDatasets() {
    }

    /**
     * @param reader  a reader the kit built
     * @param dataset what it reads
     * @param <T>     the reader's type
     * @return the reader
     */
    public static <T> T input(T reader, LineageDataset dataset) {
        record(reader, new Datasets(List.of(dataset), List.of()));
        return reader;
    }

    /**
     * @param writer  a writer the kit built
     * @param dataset what it writes
     * @param <T>     the writer's type
     * @return the writer
     */
    public static <T> T output(T writer, LineageDataset dataset) {
        record(writer, new Datasets(List.of(), List.of(dataset)));
        return writer;
    }

    private static void record(Object component, Datasets datasets) {
        if (component == null) {
            return;
        }
        COMPONENTS.merge(component, datasets, Datasets::plus);
        StepContext context = StepSynchronizationManager.getContext();
        if (context != null && context.getStepExecution().getJobExecution() != null) {
            RUNS.merge(context.getStepExecution().getJobExecution().getId(), datasets, Datasets::plus);
        }
    }

    /**
     * @param step       a step the kit built
     * @param components its reader, processor, writer (any may be {@code null} or not the kit's)
     */
    public static void step(Step step, Object... components) {
        Datasets datasets = Datasets.NONE;
        for (Object component : components) {
            if (component != null) {
                datasets = datasets.plus(COMPONENTS.getOrDefault(component, Datasets.NONE));
            }
        }
        STEPS.put(step, datasets);
    }

    /**
     * @param job         the job that runs
     * @param executionId its execution
     * @return what its steps read and write, as far as the kit knows
     */
    public static Datasets of(Job job, Long executionId) {
        Datasets datasets = Datasets.NONE;
        if (job instanceof ListableStepLocator locator) {
            for (String name : locator.getStepNames()) {
                try {
                    Step step = locator.getStep(name);
                    datasets = datasets.plus(STEPS.getOrDefault(step, Datasets.NONE));
                } catch (RuntimeException ignored) {
                    // listed but not resolvable: nothing to add
                }
            }
        }
        if (executionId != null) {
            datasets = datasets.plus(RUNS.getOrDefault(executionId, Datasets.NONE));
        }
        return datasets;
    }

    /**
     * @param executionId a job execution that ended
     */
    public static void forget(Long executionId) {
        if (executionId != null) {
            RUNS.remove(executionId);
        }
    }

    /**
     * Inputs and outputs, each once.
     *
     * @param inputs  the datasets read
     * @param outputs the datasets written
     */
    public record Datasets(List<LineageDataset> inputs, List<LineageDataset> outputs) {

        /** No datasets. */
        public static final Datasets NONE = new Datasets(List.of(), List.of());

        /**
         * @param other more datasets
         * @return both, without repeats
         */
        public Datasets plus(Datasets other) {
            if (other == null || other == NONE) {
                return this;
            }
            if (this == NONE) {
                return other;
            }
            return new Datasets(union(inputs, other.inputs), union(outputs, other.outputs));
        }

        private static List<LineageDataset> union(List<LineageDataset> left, List<LineageDataset> right) {
            Set<LineageDataset> all = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            List<LineageDataset> result = new ArrayList<>();
            for (LineageDataset dataset : left) {
                if (all.add(dataset)) {
                    result.add(dataset);
                }
            }
            for (LineageDataset dataset : right) {
                if (all.add(dataset)) {
                    result.add(dataset);
                }
            }
            return List.copyOf(result);
        }
    }

    /** For tests: what a component recorded. */
    static Datasets component(Object component) {
        return COMPONENTS.getOrDefault(component, Datasets.NONE);
    }
}
