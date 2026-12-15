package com.adhar.kit.test.temporal;

import com.adhar.kit.test.temporal.changed.ReorderedReminderImpl;
import com.adhar.kit.test.temporal.sample.Reminder;
import com.adhar.kit.test.temporal.sample.ReminderActivitiesImpl;
import com.adhar.kit.test.temporal.sample.ReminderImpl;
import io.temporal.client.WorkflowClient;
import io.temporal.client.WorkflowClientOptions;
import io.temporal.client.WorkflowOptions;
import io.temporal.testing.TestEnvironmentOptions;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HistoryReplayerTest {

    /** Two recorded runs, on two task queues (a replay does not depend on the queue). */
    static final String HISTORIES = "temporal-histories";

    @Test
    void everyRecordedRunReplaysOnTheCodeThatRecordedIt() {
        assertThatCode(() -> HistoryReplayer.forWorkflows(ReminderImpl.class).replayAll(HISTORIES))
                .doesNotThrowAnyException();
        assertThatCode(() -> HistoryReplayer.forWorkflows(ReminderImpl.class).replayAll("/" + HISTORIES + "/"))
                .doesNotThrowAnyException();
    }

    @Test
    void aNonDeterministicEditFailsNamingEveryHistoryItBreaks() {
        assertThatThrownBy(() -> HistoryReplayer.forWorkflows(ReorderedReminderImpl.class).replayAll(HISTORIES))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("2 recorded run(s) no longer replay")
                .hasMessageContaining(HISTORIES + "/reminder-alice.json")
                .hasMessageContaining(HISTORIES + "/reminder-bob.json")
                .hasMessageContaining("Workflow.getVersion")
                .satisfies(error -> assertThat(error.getSuppressed()).hasSize(2));
    }

    @Test
    void aDirectoryWithNoHistoriesFailsRatherThanPassing() {
        assertThatThrownBy(() -> HistoryReplayer.forWorkflows(ReminderImpl.class).replayAll("no-such-histories"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("No histories in classpath:no-such-histories");
    }

    @Test
    void aRecordedRunReplaysFromItsFileAndAnEditedOneDoesNot(@TempDir Path directory) throws Exception {
        Path file = runAndRecord(directory, "reminder-carol", Reminder.TASK_QUEUE, "carol");

        assertThat(file).isEqualTo(directory.resolve("reminder-carol.json"));
        assertThat(Files.readString(file)).contains("\"events\"").contains("EVENT_TYPE_WORKFLOW_EXECUTION_STARTED").endsWith("\n");
        assertThatCode(() -> HistoryReplayer.forWorkflows(ReminderImpl.class).replay(file)).doesNotThrowAnyException();
        assertThatThrownBy(() -> HistoryReplayer.forWorkflows(ReorderedReminderImpl.class).replay(file))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(file.toString());
    }

    @Test
    void aWorkflowIdThatIsNotAFileNameIsRefused(@TempDir Path directory) {
        for (String id : List.of("../escape", "a/b", ".hidden", "")) {
            assertThatThrownBy(() -> HistoryReplayer.record(null, id, directory))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void anUnreadableFileFailsAsATestFailure(@TempDir Path directory) {
        Path missing = directory.resolve("missing.json");

        assertThatThrownBy(() -> HistoryReplayer.forWorkflows(ReminderImpl.class).replay(missing))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("Could not read the history");
    }

    /** Records the fixtures above from the current code (run on purpose, never in CI). */
    @Test
    @EnabledIfSystemProperty(named = "histories.record", matches = "true")
    void record() throws Exception {
        Path directory = Path.of("src/test/resources", HISTORIES);
        runAndRecord(directory, "reminder-alice", Reminder.TASK_QUEUE, "alice");
        runAndRecord(directory, "reminder-bob", Reminder.TASK_QUEUE + "-b", "bob");
    }

    private static Path runAndRecord(Path directory, String workflowId, String queue, String name) throws Exception {
        try (TestWorkflowEnvironment environment = TestWorkflowEnvironment.newInstance(TestEnvironmentOptions.newBuilder()
                // A fixed identity: the default names the recording machine.
                .setWorkflowClientOptions(WorkflowClientOptions.newBuilder().setIdentity("adhar-replay-recorder").build())
                .build())) {
            Worker worker = environment.newWorker(queue);
            worker.registerWorkflowImplementationTypes(ReminderImpl.class);
            worker.registerActivitiesImplementations(new ReminderActivitiesImpl());
            environment.start();
            WorkflowClient client = environment.getWorkflowClient();
            Reminder reminder = client.newWorkflowStub(Reminder.class,
                    WorkflowOptions.newBuilder().setTaskQueue(queue).setWorkflowId(workflowId).build());

            assertThat(reminder.remind(name)).isEqualTo("reminded " + name);
            return HistoryReplayer.record(client, workflowId, directory);
        }
    }
}
