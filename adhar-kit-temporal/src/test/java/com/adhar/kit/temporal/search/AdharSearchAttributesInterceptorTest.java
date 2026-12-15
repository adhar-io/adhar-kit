package com.adhar.kit.temporal.search;

import com.adhar.kit.temporal.sample.Greeting;
import com.adhar.kit.temporal.sample.GreetingActivitiesImpl;
import com.adhar.kit.temporal.sample.GreetingImpl;
import io.temporal.api.enums.v1.IndexedValueType;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.client.WorkflowOptions;
import io.temporal.client.WorkflowStub;
import io.temporal.common.SearchAttributes;
import io.temporal.testing.TestEnvironmentOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Every start carries AdharApplication / AdharEnvironment, unless the caller set its own. */
class AdharSearchAttributesInterceptorTest {

    private TestWorkflowEnvironment env;
    private WorkflowClient client;

    @BeforeEach
    void start() {
        env = TestWorkflowEnvironment.newInstance(TestEnvironmentOptions.newBuilder()
                .setWorkflowClientOptions(WorkflowClientOptions.newBuilder()
                        .setInterceptors(new AdharSearchAttributesInterceptor("orders", "dev")).build())
                .build());
        env.registerSearchAttribute("AdharApplication", IndexedValueType.INDEXED_VALUE_TYPE_KEYWORD);
        env.registerSearchAttribute("AdharEnvironment", IndexedValueType.INDEXED_VALUE_TYPE_KEYWORD);
        Worker worker = env.newWorker(Greeting.TASK_QUEUE);
        worker.registerWorkflowImplementationTypes(GreetingImpl.class);
        worker.registerActivitiesImplementations(new GreetingActivitiesImpl());
        env.start();
        client = env.getWorkflowClient();
    }

    @AfterEach
    void stop() {
        env.close();
    }

    private SearchAttributes run(WorkflowOptions.Builder options) {
        Greeting greeting = client.newWorkflowStub(Greeting.class, options.setTaskQueue(Greeting.TASK_QUEUE).build());
        greeting.greet("x");
        return WorkflowStub.fromTyped(greeting).describe().getTypedSearchAttributes();
    }

    @Test
    void aStartIsStampedWithTheApplicationAndEnvironment() {
        SearchAttributes attributes = run(WorkflowOptions.newBuilder().setWorkflowId("stamped"));

        assertThat(attributes.get(AdharSearchAttributesInterceptor.APPLICATION)).isEqualTo("orders");
        assertThat(attributes.get(AdharSearchAttributesInterceptor.ENVIRONMENT)).isEqualTo("dev");
    }

    @Test
    void aValueTheCallerSetIsKept() {
        SearchAttributes attributes = run(WorkflowOptions.newBuilder().setWorkflowId("caller-set")
                .setTypedSearchAttributes(SearchAttributes.newBuilder()
                        .set(AdharSearchAttributesInterceptor.ENVIRONMENT, "test").build()));

        assertThat(attributes.get(AdharSearchAttributesInterceptor.APPLICATION)).isEqualTo("orders");
        assertThat(attributes.get(AdharSearchAttributesInterceptor.ENVIRONMENT)).isEqualTo("test");
    }

    @Test
    void signalWithStartIsStampedToo() {
        WorkflowStub stub = client.newUntypedWorkflowStub("Greeting",
                WorkflowOptions.newBuilder().setWorkflowId("signal-with-start").setTaskQueue(Greeting.TASK_QUEUE).build());
        stub.signalWithStart("unhandled", new Object[0], new Object[] {"y"});
        stub.getResult(String.class);

        assertThat(stub.describe().getTypedSearchAttributes().get(AdharSearchAttributesInterceptor.APPLICATION)).isEqualTo("orders");
    }

    @Test
    void withNothingToStampTheStartIsUnchanged() {
        AdharSearchAttributesInterceptor none = new AdharSearchAttributesInterceptor(null, " ");
        var input = new io.temporal.common.interceptors.WorkflowClientCallsInterceptor.WorkflowStartInput("id", "T",
                io.temporal.common.interceptors.Header.empty(), new Object[0],
                WorkflowOptions.newBuilder().setTaskQueue("q").build());

        assertThat(none.stamp(input)).isSameAs(input);
    }
}
