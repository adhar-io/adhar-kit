package com.adhar.kit.test.temporal.sample;

import io.temporal.activity.ActivityOptions;
import io.temporal.spring.boot.WorkflowImpl;
import io.temporal.workflow.Workflow;

import java.time.Duration;

/** Waits an hour (a durable timer), then sends the reminder. */
@WorkflowImpl(taskQueues = "${adhar.temporal.task-queue}")
public class ReminderImpl implements Reminder {

    private final ReminderActivities activities = Workflow.newActivityStub(ReminderActivities.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(10)).build());

    @Override
    public String remind(String name) {
        Workflow.sleep(Duration.ofHours(1));
        return activities.send(name);
    }
}
