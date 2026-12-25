package com.adhar.kit.batch.chunking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.step.StepContribution;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.integration.chunk.ChunkResponse;

import static org.assertj.core.api.Assertions.assertThat;

class StaleReplyGuardTest {

    private static final JobInstance INSTANCE = new JobInstance(7L, "scoreJob");

    private static StepExecution step(long jobExecutionId, long stepExecutionId) {
        JobExecution execution = new JobExecution(jobExecutionId, INSTANCE, new JobParameters());
        return new StepExecution(stepExecutionId, "scoreStep", execution);
    }

    private static ChunkResponse reply(StepExecution step, int sequence) {
        return new ChunkResponse(true, sequence, INSTANCE.getInstanceId(), new StepContribution(step));
    }

    @Test
    @DisplayName("only replies of the step execution running in this pod are counted, each sequence once")
    void admits_only_the_live_step() {
        StaleReplyGuard guard = new StaleReplyGuard();
        StepExecution live = step(20, 200);

        assertThat(guard.admit(reply(live, 0)).admitted()).as("no step running yet").isFalse();
        guard.open(live);
        assertThat(guard.admit(reply(live, 0)).admitted()).isTrue();
        assertThat(guard.admit(reply(live, 0)).reason()).as("a duplicate").contains("already answered");
        assertThat(guard.admit(reply(step(19, 190), 1)).reason()).as("an earlier execution of the same instance")
                .contains("job execution 19");
        assertThat(guard.admit(reply(step(20, 201), 1)).reason()).as("another step of this execution")
                .contains("step execution 201");
        assertThat(guard.admit(new ChunkResponse(true, 2, 7L, null)).admitted()).isFalse();
        assertThat(guard.admit(reply(live, 1)).admitted()).isTrue();

        guard.close(live);
        assertThat(guard.admit(reply(live, 2)).admitted()).as("after the step").isFalse();
    }

    @Test
    @DisplayName("closing an earlier step does not close a later one already opened")
    void close_keeps_a_later_step() {
        StaleReplyGuard guard = new StaleReplyGuard();
        StepExecution first = step(20, 200);
        StepExecution second = step(20, 201);
        guard.open(first);
        guard.open(second);
        guard.close(first);

        assertThat(guard.admit(reply(second, 0)).admitted()).isTrue();
    }
}
