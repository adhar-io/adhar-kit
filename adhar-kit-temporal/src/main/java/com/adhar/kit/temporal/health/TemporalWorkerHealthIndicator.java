package com.adhar.kit.temporal.health;

import io.grpc.health.v1.HealthCheckResponse;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.worker.WorkerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * Readiness, registered as {@code temporal}: the frontend answers, and - for a worker - this pod's workers
 * are polling. Include it in the readiness group only
 * ({@code management.endpoint.health.group.readiness.include=readinessState,temporal}): a Temporal outage
 * must not restart every worker in the cluster through liveness; they reconnect on their own.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class TemporalWorkerHealthIndicator extends AbstractHealthIndicator {

    private final ObjectProvider<WorkflowServiceStubs> stubs;
    private final ObjectProvider<WorkerFactory> workers;
    private final String taskQueue;
    private final boolean worker;

    /**
     * @param stubs     the starter's stubs
     * @param workers   the starter's worker factory (absent in a client)
     * @param taskQueue the task queue, for the details
     * @param worker    whether the service must be polling to be ready
     */
    public TemporalWorkerHealthIndicator(ObjectProvider<WorkflowServiceStubs> stubs, ObjectProvider<WorkerFactory> workers,
                                         String taskQueue, boolean worker) {
        super("Temporal is not reachable");
        this.stubs = stubs;
        this.workers = workers;
        this.taskQueue = taskQueue;
        this.worker = worker;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        WorkflowServiceStubs service = stubs.getIfAvailable();
        if (service == null) {
            builder.unknown().withDetail("reason", "no Temporal client");
            return;
        }
        HealthCheckResponse health = service.healthCheck();
        builder.withDetail("frontend", health.getStatus().name());
        boolean serving = health.getStatus() == HealthCheckResponse.ServingStatus.SERVING;
        if (worker) {
            WorkerFactory factory = workers.getIfAvailable();
            boolean polling = factory != null && factory.isStarted() && !factory.isShutdown();
            builder.withDetail("taskQueue", taskQueue == null ? "" : taskQueue).withDetail("workersStarted", polling);
            serving = serving && polling;
        }
        if (serving) {
            builder.up();
        } else {
            builder.down();
        }
    }
}
