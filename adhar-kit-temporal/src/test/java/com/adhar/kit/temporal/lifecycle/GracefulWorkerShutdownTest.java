package com.adhar.kit.temporal.lifecycle;

import io.temporal.worker.WorkerFactory;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Stop polling first, then wait for running tasks - and only for a factory that is running. */
class GracefulWorkerShutdownTest {

    @SuppressWarnings("unchecked")
    private static ObjectProvider<WorkerFactory> provider(WorkerFactory f) {
        ObjectProvider<WorkerFactory> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(f);
        return p;
    }

    @Test
    void pollingStopsThenRunningTasksGetTheTimeout() {
        WorkerFactory factory = mock(WorkerFactory.class);
        when(factory.isStarted()).thenReturn(true);
        GracefulWorkerShutdown shutdown = new GracefulWorkerShutdown(provider(factory), Duration.ofSeconds(45));
        shutdown.start();
        assertThat(shutdown.isRunning()).isTrue();

        shutdown.stop();

        InOrder order = inOrder(factory);
        order.verify(factory).shutdown();
        order.verify(factory).awaitTermination(45_000, TimeUnit.MILLISECONDS);
        assertThat(shutdown.isRunning()).isFalse();
    }

    @Test
    void aFactoryThatNeverStartedOrAlreadyStoppedIsLeftAlone() {
        WorkerFactory notStarted = mock(WorkerFactory.class);
        new GracefulWorkerShutdown(provider(notStarted), Duration.ofSeconds(1)).stop();
        verify(notStarted, never()).shutdown();

        WorkerFactory stopped = mock(WorkerFactory.class);
        when(stopped.isStarted()).thenReturn(true);
        when(stopped.isShutdown()).thenReturn(true);
        new GracefulWorkerShutdown(provider(stopped), Duration.ofSeconds(1)).stop();
        verify(stopped, never()).shutdown();

        new GracefulWorkerShutdown(provider(null), Duration.ofSeconds(1)).stop();
    }

    @Test
    void itStopsBeforeTheWebServerAndTheClient() {
        assertThat(new GracefulWorkerShutdown(provider(null), Duration.ZERO).getPhase())
                .isGreaterThan(org.springframework.context.SmartLifecycle.DEFAULT_PHASE - 2048 - 1024);
    }
}
