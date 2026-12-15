package com.adhar.kit.temporal.health;

import io.grpc.health.v1.HealthCheckResponse;
import io.temporal.serviceclient.WorkflowServiceStubs;
import io.temporal.worker.WorkerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Readiness: the frontend serves AND (for a worker) the workers poll. */
class TemporalWorkerHealthIndicatorTest {

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(value);
        return p;
    }

    private static WorkflowServiceStubs stubs(HealthCheckResponse.ServingStatus status) {
        WorkflowServiceStubs s = mock(WorkflowServiceStubs.class);
        when(s.healthCheck()).thenReturn(HealthCheckResponse.newBuilder().setStatus(status).build());
        return s;
    }

    private static WorkerFactory factory(boolean started, boolean shutdown) {
        WorkerFactory f = mock(WorkerFactory.class);
        when(f.isStarted()).thenReturn(started);
        when(f.isShutdown()).thenReturn(shutdown);
        return f;
    }

    private static Health check(WorkflowServiceStubs stubs, WorkerFactory factory, boolean worker) {
        return new TemporalWorkerHealthIndicator(provider(stubs), provider(factory), "orders", worker).health(true);
    }

    @Test
    void aServingFrontendAndPollingWorkersAreReady() {
        Health h = check(stubs(HealthCheckResponse.ServingStatus.SERVING), factory(true, false), true);

        assertThat(h.getStatus()).isEqualTo(Status.UP);
        assertThat(h.getDetails()).containsEntry("frontend", "SERVING").containsEntry("taskQueue", "orders");
    }

    @Test
    void workersThatStoppedPollingAreNotReady() {
        assertThat(check(stubs(HealthCheckResponse.ServingStatus.SERVING), factory(true, true), true).getStatus()).isEqualTo(Status.DOWN);
        assertThat(check(stubs(HealthCheckResponse.ServingStatus.SERVING), factory(false, false), true).getStatus()).isEqualTo(Status.DOWN);
        assertThat(check(stubs(HealthCheckResponse.ServingStatus.SERVING), null, true).getStatus()).isEqualTo(Status.DOWN);
    }

    @Test
    void aFrontendThatDoesNotServeIsNotReady() {
        assertThat(check(stubs(HealthCheckResponse.ServingStatus.NOT_SERVING), factory(true, false), true).getStatus())
                .isEqualTo(Status.DOWN);
    }

    @Test
    void aClientIsReadyOnTheFrontendAlone() {
        Health h = check(stubs(HealthCheckResponse.ServingStatus.SERVING), null, false);

        assertThat(h.getStatus()).isEqualTo(Status.UP);
        assertThat(h.getDetails()).doesNotContainKey("workersStarted");
    }

    @Test
    void withoutAClientTheStatusIsUnknown() {
        assertThat(check(null, null, true).getStatus()).isEqualTo(Status.UNKNOWN);
    }
}
