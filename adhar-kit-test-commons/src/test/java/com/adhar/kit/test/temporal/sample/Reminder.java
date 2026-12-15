package com.adhar.kit.test.temporal.sample;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** A workflow with a durable timer and an activity, the smallest shape replay can tell apart. */
@WorkflowInterface
public interface Reminder {

    /** The task queue the sample worker polls. */
    String TASK_QUEUE = "reminders";

    /**
     * @param name who to remind
     * @return the reminder sent
     */
    @WorkflowMethod
    String remind(String name);
}
