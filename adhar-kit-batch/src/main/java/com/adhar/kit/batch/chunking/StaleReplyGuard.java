package com.adhar.kit.batch.chunking;

import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.integration.chunk.ChunkResponse;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The manager half of remote chunking's safety (design 0025 §5.11, like §5.10's stale-request
 * guard): a reply counts only for the execution that is running now. Spring Batch Integration
 * routes replies by JobInstance, so without this a reply a worker sent for an EARLIER execution of
 * the same instance (a failed attempt's backlog, still in the reply queue when the restart begins)
 * would be counted as one of the restart's chunks, and the restart could finish while one of its own
 * chunks was still unwritten.
 *
 * <p>The manager step opens the guard with its step execution when it starts ({@link #open}) and
 * closes it when it ends. A reply is admitted only when its contribution's step execution is the
 * open one (the step execution of the job execution that is STARTED in this pod) and its sequence
 * has not been admitted before; anything else is discarded and logged, never counted. A duplicate
 * (one chunk answered twice, by a worker whose acknowledgement was lost and the worker the broker
 * redelivered the chunk to) is discarded the same way.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public class StaleReplyGuard {

    private final AtomicReference<Live> live = new AtomicReference<>();

    /**
     * @param stepExecution the manager step execution that starts now
     */
    public void open(StepExecution stepExecution) {
        live.set(new Live(stepExecution.getJobExecution().getId(), stepExecution.getId(), ConcurrentHashMap.newKeySet()));
    }

    /**
     * @param stepExecution the manager step execution that ended; a later one already opened is kept
     */
    public void close(StepExecution stepExecution) {
        live.updateAndGet(current -> current != null && current.stepExecutionId == stepExecution.getId() ? null : current);
    }

    /**
     * @param response a reply read from the reply queue
     * @return whether to count it, and why not
     */
    public Verdict admit(ChunkResponse response) {
        StepContribution contribution = response.getStepContribution();
        StepExecution origin = contribution == null ? null : contribution.getStepExecution();
        if (origin == null) {
            return Verdict.discard("it names no step execution");
        }
        Live current = live.get();
        if (current == null) {
            return Verdict.discard("it answers job execution " + origin.getJobExecution().getId()
                    + " and no chunked step is running in this pod");
        }
        if (origin.getJobExecution().getId() != current.jobExecutionId) {
            return Verdict.discard("it answers job execution " + origin.getJobExecution().getId()
                    + ", and the execution STARTED in this pod is " + current.jobExecutionId);
        }
        if (origin.getId() != current.stepExecutionId) {
            return Verdict.discard("it answers step execution " + origin.getId() + " (" + origin.getStepName()
                    + "), and the running one is " + current.stepExecutionId);
        }
        if (!current.sequences.add(response.getSequence())) {
            return Verdict.discard("chunk " + response.getSequence() + " of step execution " + current.stepExecutionId
                    + " was already answered");
        }
        return new Verdict(true, "live");
    }

    private record Live(long jobExecutionId, long stepExecutionId, Set<Integer> sequences) {
    }

    /**
     * @param admitted whether the reply counts
     * @param reason   why, for the log
     */
    public record Verdict(boolean admitted, String reason) {

        static Verdict discard(String reason) {
            return new Verdict(false, reason);
        }
    }
}
