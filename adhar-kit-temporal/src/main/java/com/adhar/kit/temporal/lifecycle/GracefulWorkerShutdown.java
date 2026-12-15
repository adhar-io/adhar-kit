package com.adhar.kit.temporal.lifecycle;

import io.temporal.worker.WorkerFactory;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * On shutdown (a rollout, a node drain) stop polling FIRST, then give the tasks this pod already holds
 * {@code adhar.temporal.shutdown-timeout} to finish, before anything they depend on is closed (F-17). The
 * starter's own {@code destroyMethod} is an immediate {@code shutdown()} with no wait. A task that does not
 * finish in time is not lost - Temporal hands it to another worker once its timeout passes - but finishing
 * it here is faster. Keep the timeout at least five seconds below the pod's terminationGracePeriodSeconds.
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Slf4j
public class GracefulWorkerShutdown implements SmartLifecycle {

    /** Stops before every lifecycle bean at a lower phase: the web server, the client. */
    public static final int PHASE = Integer.MAX_VALUE - 1000;

    private final ObjectProvider<WorkerFactory> workers;
    private final Duration timeout;
    private volatile boolean running;

    /**
     * @param workers the starter's worker factory
     * @param timeout how long running tasks get
     */
    public GracefulWorkerShutdown(ObjectProvider<WorkerFactory> workers, Duration timeout) {
        this.workers = workers;
        this.timeout = timeout;
    }

    @Override
    public void start() {
        running = true;
    }

    @Override
    public void stop() {
        running = false;
        WorkerFactory factory = workers.getIfAvailable();
        if (factory == null || !factory.isStarted() || factory.isShutdown()) {
            return;
        }
        log.info("Temporal: stopped polling; waiting up to {} for running tasks", timeout);
        factory.shutdown();
        factory.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return PHASE;
    }
}
