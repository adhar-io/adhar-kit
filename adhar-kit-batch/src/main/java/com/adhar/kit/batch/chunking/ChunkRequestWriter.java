package com.adhar.kit.batch.chunking;

import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.integration.chunk.AsynchronousFailureException;
import org.springframework.batch.integration.chunk.ChunkMessageChannelItemWriter;
import org.springframework.integration.core.MessagingTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * The manager step's writer (design 0025 §5.11): Spring Batch Integration's
 * {@link ChunkMessageChannelItemWriter}, which sends each chunk as a request and counts the
 * workers' replies, with three changes the platform's contract needs.
 *
 * <ul>
 *   <li><b>Time, not count.</b> The manager waits for outstanding replies, while it throttles and
 *       when the step ends, for at most {@code adhar.batch.chunking.timeout}
 *       ({@code ADHAR_BATCH_CHUNKING_TIMEOUT}), then fails the step. Spring Batch's
 *       {@code maxWaitTimeouts} counts polls, received replies included, so it bounds neither.</li>
 *   <li><b>The stale-reply guard.</b> The step opens the {@link StaleReplyGuard} with its own step
 *       execution when it starts and closes it when it ends, so only this execution's replies are
 *       counted.</li>
 *   <li><b>No backlog wait on restart.</b> Spring Batch's writer, reopened by a restart, waits for
 *       the replies the failed execution was still expecting. The guard discards those (they answer
 *       another execution), so waiting could only time out; this writer starts the restart from the
 *       reader state the failed execution committed, Spring Batch's restart semantics. A chunk a
 *       worker wrote whose reply was lost may therefore be written again: writers must be idempotent
 *       (an upsert, staged S3 parts).</li>
 * </ul>
 *
 * @param <T> the type read, sent to the workers as it is
 * @author Adhar Platform Team
 * @since 0.1.0
 */
@Slf4j
public class ChunkRequestWriter<T> extends ChunkMessageChannelItemWriter<T> {

    /** The writer's own ExecutionContext keys: requests sent and replies counted. */
    static final String EXPECTED = ChunkMessageChannelItemWriter.class.getName() + ".EXPECTED";
    static final String ACTUAL = ChunkMessageChannelItemWriter.class.getName() + ".ACTUAL";

    /** The longest single wait for one reply; the deadline is checked between waits. */
    static final Duration POLL = Duration.ofSeconds(1);

    private final StaleReplyGuard guard;
    private final Runnable startReplies;
    private final Duration timeout;
    private final Clock clock;

    /**
     * @param transport     the manager's side of the queues
     * @param timeout       {@code adhar.batch.chunking.timeout}, {@code null} to wait until the pod's deadline
     * @param throttleLimit chunks in flight before the writer waits for a reply
     * @param clock         the clock of the deadline
     */
    public ChunkRequestWriter(ChunkingManagerTransport transport, Duration timeout, int throttleLimit, Clock clock) {
        this.guard = transport.guard();
        this.startReplies = transport::startReplies;
        this.timeout = timeout;
        this.clock = clock;
        MessagingTemplate template = new MessagingTemplate();
        template.setDefaultChannel(transport.requests());
        template.setReceiveTimeout(timeout == null ? POLL.toMillis() : Math.max(1, Math.min(POLL.toMillis(),
                timeout.toMillis())));
        setMessagingOperations(template);
        setReplyChannel(transport.replies());
        setThrottleLimit(throttleLimit);
    }

    @Override
    public void beforeStep(StepExecution stepExecution) {
        guard.open(stepExecution);
        startReplies.run();
        super.beforeStep(stepExecution);
    }

    @Override
    public ExitStatus afterStep(StepExecution stepExecution) {
        try {
            return super.afterStep(stepExecution);
        } finally {
            guard.close(stepExecution);
        }
    }

    @Override
    public void open(ExecutionContext executionContext) {
        if (executionContext.containsKey(EXPECTED) && executionContext.containsKey(ACTUAL)) {
            int backlog = executionContext.getInt(EXPECTED) - executionContext.getInt(ACTUAL);
            if (backlog > 0) {
                log.info("The execution this one restarts was still waiting for {} chunk reply(ies). They answer that "
                        + "execution, so they are not awaited: the restart reads on from the last committed reader "
                        + "state, and a chunk whose reply was lost may be written again", backlog);
            }
        }
    }

    @Override
    public void write(Chunk<? extends T> items) throws Exception {
        Instant deadline = deadline();
        while (localState.getExpecting() > throttleLimit) {
            if (deadline != null && !clock.instant().isBefore(deadline)) {
                throw new AsynchronousFailureException("No chunk reply within adhar.batch.chunking.timeout (" + timeout
                        + ") while " + localState.getExpecting() + " chunk(s) were outstanding: are the workers "
                        + "running and reading queue requests?");
            }
            getNextResult();
        }
        super.write(items);
    }

    @Override
    protected boolean waitForResults() throws AsynchronousFailureException {
        Instant deadline = deadline();
        Throwable failure = null;
        log.info("Waiting for {} chunk reply(ies){}", localState.getExpecting(),
                timeout == null ? "" : " for at most " + timeout);
        while (localState.getExpecting() > 0 && (deadline == null || clock.instant().isBefore(deadline))) {
            try {
                getNextResult();
            } catch (AsynchronousFailureException ex) {
                log.error("A worker failed a chunk; still collecting {} outstanding reply(ies)",
                        localState.getExpecting(), ex);
                failure = ex;
            }
        }
        if (failure != null) {
            throw wrapIfNecessary(failure);
        }
        return localState.getExpecting() <= 0;
    }

    private Instant deadline() {
        return timeout == null ? null : clock.instant().plus(timeout);
    }
}
