package com.adhar.kit.test.temporal;

import com.adhar.kit.test.temporal.sample.Reminder;
import com.adhar.kit.test.temporal.sample.ReminderApplication;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.PropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.support.TestPropertySourceUtils;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The annotation on a worker whose configuration carries the platform's connection, half of it (the
 * situation of a test in a CI pod): the context starts on the in-process server, the workflow runs,
 * and the test's own properties still come first.
 */
@AdharTemporalTest(classes = ReminderApplication.class, properties = {
        "adhar.temporal.enabled=true",
        "adhar.temporal.task-queue=" + Reminder.TASK_QUEUE,
        "spring.temporal.workers-auto-discovery.packages=com.adhar.kit.test.temporal.sample"})
@TestPropertySource(locations = "classpath:temporal/platform-connection.properties")
class AdharTemporalTestTest {

    @Autowired
    WorkflowClient client;

    @Autowired
    TestWorkflowEnvironment testEnvironment;

    @Autowired
    ConfigurableEnvironment environment;

    @Test
    void aWorkflowRunsOnTheInProcessServerWhateverThePlatformSettingsSay() {
        Reminder reminder = client.newWorkflowStub(Reminder.class,
                WorkflowOptions.newBuilder().setTaskQueue(Reminder.TASK_QUEUE).setWorkflowId("annotated-1").build());

        // An hour's durable timer: the test server skips the time.
        assertThat(reminder.remind("dana")).isEqualTo("reminded dana");
        assertThat(testEnvironment.getWorkflowClient().getOptions().getNamespace()).isEqualTo("default");
    }

    @Test
    void thePlatformConnectionIsOffAndTheTestsOwnPropertiesStillWin() {
        assertThat(environment.getProperty("spring.temporal.test-server.enabled")).isEqualTo("true");
        assertThat(environment.getProperty("spring.temporal.connection.target")).isEmpty();
        assertThat(environment.getProperty("adhar.temporal.tls.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("adhar.temporal.oidc.client-id")).isEmpty();
        assertThat(environment.getProperty("adhar.temporal.task-queue")).isEqualTo(Reminder.TASK_QUEUE);

        List<String> order = new ArrayList<>();
        for (PropertySource<?> source : environment.getPropertySources()) {
            order.add(source.getName());
        }
        int inlined = order.indexOf(TestPropertySourceUtils.INLINED_PROPERTIES_PROPERTY_SOURCE_NAME);
        int kit = order.indexOf(AdharTemporalTestContextCustomizerFactory.PROPERTY_SOURCE_NAME);
        int platformFile = indexContaining(order, "platform-connection.properties");
        assertThat(inlined).isNotNegative();
        assertThat(kit).isEqualTo(inlined + 1);
        assertThat(platformFile).isGreaterThan(kit);
    }

    private static int indexContaining(List<String> names, String fragment) {
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).contains(fragment)) {
                return i;
            }
        }
        return -1;
    }
}
