package com.adhar.kit.temporal.sample;

import io.temporal.workflow.WorkflowInterface;
import io.temporal.workflow.WorkflowMethod;

/** A one-activity workflow the kit's tests run on the in-process server. */
@WorkflowInterface
public interface Greeting {

    /** The task queue the tests' worker polls. */
    String TASK_QUEUE = "kit-test";

    @WorkflowMethod
    String greet(String name);
}
