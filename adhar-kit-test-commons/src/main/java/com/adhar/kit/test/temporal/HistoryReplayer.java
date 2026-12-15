package com.adhar.kit.test.temporal;

import io.temporal.client.WorkflowClient;
import io.temporal.common.WorkflowExecutionHistory;
import io.temporal.testing.TestWorkflowEnvironment;
import io.temporal.worker.Worker;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Replays RECORDED workflow histories against the current workflow code (design 0029 §10.2, T4-K2).
 *
 * <p>A run that is in flight when a new version deploys is continued by the new code, which must
 * take the same path through it; when it would not, the run's next workflow task fails with a
 * non-determinism error in production. Replaying the histories of real runs in the build makes that
 * a test failure instead:</p>
 *
 * <pre>{@code
 * @Test
 * void everyRecordedRunReplaysOnTheCurrentCode() {
 *     HistoryReplayer.forWorkflows(OrderWorkflowImpl.class).replayAll("histories");
 * }
 * }</pre>
 *
 * <p>Every {@code *.json} history in the directory is replayed and every failure is reported
 * together, each with the file it came from. A directory with no histories FAILS: a replay test
 * that replays nothing is indistinguishable from one that passes. A deliberate change is guarded
 * with {@code Workflow.getVersion}, after which the old histories replay again; histories describe
 * behaviour that is gone for good only once no such run can still be open, and are then recorded
 * again with {@link #record(WorkflowClient, String, Path)}.</p>
 *
 * <p>Activities never run during a replay (their results are in the history), so only workflow
 * implementation classes are registered.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public final class HistoryReplayer {

    private static final String REPLAY_QUEUE = "adhar-history-replay";

    private static final Pattern SAFE_FILE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    private final List<Class<?>> workflowTypes;

    private HistoryReplayer(List<Class<?>> workflowTypes) {
        this.workflowTypes = workflowTypes;
    }

    /**
     * @param workflowType a workflow implementation class
     * @param more         further workflow implementation classes (child workflows, for example)
     * @return a replayer for those workflow implementations
     */
    public static HistoryReplayer forWorkflows(Class<?> workflowType, Class<?>... more) {
        List<Class<?>> types = new ArrayList<>();
        types.add(Objects.requireNonNull(workflowType, "workflowType"));
        types.addAll(Arrays.asList(more));
        return new HistoryReplayer(List.copyOf(types));
    }

    /**
     * Replays every {@code *.json} history in a classpath directory.
     *
     * @param classpathDirectory the directory on the test classpath, such as {@code histories}
     * @throws AssertionError naming every history that no longer replays, or when there are none
     */
    public void replayAll(String classpathDirectory) {
        String directory = trimSlashes(classpathDirectory);
        Resource[] resources;
        try {
            resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:" + directory + "/*.json");
        } catch (IOException ex) {
            throw new AssertionError("Could not list the histories in classpath:" + directory, ex);
        }
        if (resources.length == 0) {
            throw new AssertionError("No histories in classpath:" + directory + " - a replay test that replays"
                    + " nothing proves nothing; record one with HistoryReplayer.record");
        }
        List<Named> histories = new ArrayList<>();
        for (Resource resource : resources) {
            String name = directory + "/" + resource.getFilename();
            try {
                histories.add(new Named(name, resource.getContentAsString(StandardCharsets.UTF_8)));
            } catch (IOException ex) {
                throw new AssertionError("Could not read the history " + name, ex);
            }
        }
        histories.sort(Comparator.comparing(Named::name));
        replay(histories);
    }

    /**
     * Replays one history file.
     *
     * @param historyFile a history as written by {@link #record(WorkflowClient, String, Path)}
     * @throws AssertionError when it no longer replays
     */
    public void replay(Path historyFile) {
        try {
            replay(List.of(new Named(historyFile.toString(), Files.readString(historyFile))));
        } catch (IOException ex) {
            throw new AssertionError("Could not read the history " + historyFile, ex);
        }
    }

    /**
     * Writes the history of a finished (or running) workflow as {@code <workflowId>.json}, in the format
     * {@link #replayAll(String)} reads. Meant to be run on purpose, never in CI: recording again
     * replaces what the build checks.
     *
     * @param client     a client of the server that ran the workflow (in a test, the test server's)
     * @param workflowId the workflow id, which is also the file name; letters, digits, {@code .}, {@code _}, {@code -}
     * @param directory  where to write, such as {@code src/test/resources/histories}
     * @return the file written
     * @throws IOException when the file cannot be written
     */
    public static Path record(WorkflowClient client, String workflowId, Path directory) throws IOException {
        if (workflowId == null || !SAFE_FILE_NAME.matcher(workflowId).matches() || workflowId.startsWith(".")) {
            throw new IllegalArgumentException("The workflow id " + workflowId + " is not a usable file name");
        }
        Path out = directory.resolve(workflowId + ".json");
        Files.createDirectories(directory);
        Files.writeString(out, client.fetchHistory(workflowId).toJson(true) + "\n");
        return out;
    }

    private void replay(List<Named> histories) {
        List<String> failures = new ArrayList<>();
        AssertionError error = new AssertionError();
        try (TestWorkflowEnvironment environment = TestWorkflowEnvironment.newInstance()) {
            // A replay never polls, so the worker's task queue is irrelevant: one worker replays
            // histories recorded on any queue (as the SDK's own WorkflowReplayer.replayWorkflowExecutions).
            Worker worker = environment.newWorker(REPLAY_QUEUE);
            worker.registerWorkflowImplementationTypes(workflowTypes.toArray(Class<?>[]::new));
            for (Named history : histories) {
                try {
                    worker.replayWorkflowExecution(WorkflowExecutionHistory.fromJson(history.json()));
                } catch (Exception | AssertionError ex) {
                    failures.add(history.name() + ": " + ex);
                    error.addSuppressed(ex);
                }
            }
        }
        if (!failures.isEmpty()) {
            AssertionError failed = new AssertionError(failures.size() + " recorded run(s) no longer replay on the current"
                    + " workflow code - guard the change with Workflow.getVersion:\n  " + String.join("\n  ", failures));
            for (Throwable cause : error.getSuppressed()) {
                failed.addSuppressed(cause);
            }
            throw failed;
        }
    }

    private static String trimSlashes(String directory) {
        String trimmed = Objects.requireNonNull(directory, "classpathDirectory").strip();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private record Named(String name, String json) {
    }
}
