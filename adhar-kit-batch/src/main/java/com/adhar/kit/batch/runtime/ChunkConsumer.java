package com.adhar.kit.batch.runtime;

import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.parameters.JobParameters;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The pods of a remote-chunked run (design 0025 §5.11, {@code adhar.batch.distribution=chunked}):
 * what the runner asks before it lets one take part, and what a worker pod does instead of starting
 * the job. The implementation lives with the transport ({@code com.adhar.kit.batch.chunking}); it
 * exists only when Spring Batch Integration and Spring Integration AMQP are on the classpath and
 * the run is chunked.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public interface ChunkConsumer {

    /**
     * @param role the pod's effective role, {@link BatchRole#MANAGER} or {@link BatchRole#WORKER}
     * @return what makes the pod's broker connection unusable: a missing or contradictory
     *         {@code ADHAR_BATCH_CHUNKING_*} variable, one entry each; empty when it can connect
     */
    List<String> connectionProblems(BatchRole role);

    /**
     * @param job  the job the run names
     * @param role the pod's effective role
     * @return whether the job has a step this pod can play in that role (built with
     *         {@code RemoteChunking}); a job without one would otherwise run as a single run
     */
    boolean distributes(Job job, BatchRole role);

    /**
     * @param job        the job whose chunks to serve
     * @param parameters the run's resolved parameters, computed exactly as the manager computes them:
     *                   the worker reads the end of the run from that identity's executions
     * @param context    the run
     * @param stopping   whether the pod is terminating: the chunk in hand is finished, no new one taken
     * @return how the worker's part of the run ended
     */
    RunOutcome consume(Job job, JobParameters parameters, RunContext context, BooleanSupplier stopping);
}
