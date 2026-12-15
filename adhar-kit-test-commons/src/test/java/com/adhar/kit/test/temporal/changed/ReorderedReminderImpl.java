package com.adhar.kit.test.temporal.changed;

import com.adhar.kit.test.temporal.sample.Reminder;
import com.adhar.kit.test.temporal.sample.ReminderActivities;
import io.temporal.activity.ActivityOptions;
import io.temporal.workflow.Workflow;

import java.time.Duration;

/**
 * The same workflow type with the timer and the activity swapped and no {@code Workflow.getVersion}:
 * the non-deterministic edit a replay test exists to catch.
 */
public class ReorderedReminderImpl implements Reminder {

    private final ReminderActivities activities = Workflow.newActivityStub(ReminderActivities.class,
            ActivityOptions.newBuilder().setStartToCloseTimeout(Duration.ofSeconds(10)).build());

    @Override
    public String remind(String name) {
        String sent = activities.send(name);
        Workflow.sleep(Duration.ofHours(1));
        return sent;
    }
}
