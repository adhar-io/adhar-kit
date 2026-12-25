package com.adhar.kit.batch.chunking;

import com.adhar.kit.batch.runtime.BatchRole;
import com.adhar.kit.batch.runtime.ChunkConsumer;
import com.adhar.kit.batch.runtime.RunContext;
import com.adhar.kit.batch.runtime.RunOutcome;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * What the runner asks of a chunked run's pod (design 0025 §5.11): whether its connection is usable,
 * whether its job has a remote-chunking step, and, for a worker, to serve chunks.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class ChunkingRuntime implements ChunkConsumer {

    private final ChunkingSettings settings;
    private final RemoteChunking chunking;
    private final ObjectProvider<ChunkWorker> worker;

    /**
     * @param settings the run's connection settings
     * @param chunking the steps this pod built
     * @param worker   the worker (a worker pod's only)
     */
    public ChunkingRuntime(ChunkingSettings settings, RemoteChunking chunking, ObjectProvider<ChunkWorker> worker) {
        this.settings = settings;
        this.chunking = chunking;
        this.worker = worker;
    }

    @Override
    public List<String> connectionProblems(BatchRole role) {
        return settings.problems();
    }

    @Override
    public boolean distributes(Job job, BatchRole role) {
        return chunking.distributes(job, role);
    }

    @Override
    public RunOutcome consume(Job job, JobParameters parameters, RunContext context, BooleanSupplier stopping) {
        ChunkWorker chunks = worker.getIfAvailable();
        if (chunks == null) {
            return RunOutcome.invalid(RunOutcome.UNSUPPORTED, "This pod has no chunk worker: role "
                    + context.role().label() + " of a chunked run");
        }
        return chunks.serve(job, parameters, context, stopping);
    }
}
