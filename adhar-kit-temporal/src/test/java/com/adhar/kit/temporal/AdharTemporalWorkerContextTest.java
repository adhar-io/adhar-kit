package com.adhar.kit.temporal;

import com.adhar.kit.temporal.auth.AdharTemporalAuthPlugin;
import com.adhar.kit.temporal.durable.AdharDurableWorkflows;
import com.adhar.kit.temporal.lifecycle.GracefulWorkerShutdown;
import com.adhar.kit.temporal.sample.Greeting;
import com.adhar.kit.temporal.sample.SampleApplication;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.worker.WorkerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * V-19 / V-20: the Temporal Spring Boot starter 1.41.1 on this kit's Spring Boot (4.2) and gRPC/protobuf
 * (Boot's management: grpc 1.84.x, protobuf-java 4.36.x - not the versions temporal-serviceclient's POM
 * names), with the kit's auto-configuration, runs a workflow end to end on the in-process server: the
 * stubs, the client, auto-discovered workers on the kit's task queue, readiness and graceful shutdown.
 */
@SpringBootTest(classes = SampleApplication.class, properties = {
        "spring.temporal.test-server.enabled=true",
        "spring.temporal.workers-auto-discovery.packages=com.adhar.kit.temporal.sample",
        "adhar.temporal.task-queue=" + Greeting.TASK_QUEUE,
        "spring.main.web-application-type=none"})
class AdharTemporalWorkerContextTest {

    @Autowired
    WorkflowClient client;

    @Autowired
    ApplicationContext context;

    @Autowired
    @Qualifier("temporal")
    HealthIndicator readiness;

    @Test
    void aWorkflowRunsEndToEndOnTheKitsTaskQueue() {
        Greeting greeting = client.newWorkflowStub(Greeting.class,
                WorkflowOptions.newBuilder().setTaskQueue(Greeting.TASK_QUEUE).setWorkflowId("kit-context-1").build());

        assertThat(greeting.greet("adhar")).isEqualTo("hello adhar");
    }

    @Test
    void theKitsBeansAreInPlace() {
        assertThat(context.getBeansOfType(AdharTemporalAuthPlugin.class)).hasSize(1);
        assertThat(context.getBeansOfType(GracefulWorkerShutdown.class)).hasSize(1);
        assertThat(context.getBeansOfType(AdharDurableWorkflows.class)).hasSize(1);
        assertThat(context.getBean(WorkerFactory.class).isStarted()).isTrue();
    }

    @Test
    void readinessIsUpWhileTheWorkersPoll() {
        var health = readiness.health(true);

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("taskQueue", Greeting.TASK_QUEUE).containsEntry("workersStarted", true);
    }
}
