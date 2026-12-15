package com.adhar.kit.test.temporal.sample;

import io.temporal.activity.ActivityInterface;

/** The sample's one activity. */
@ActivityInterface
public interface ReminderActivities {

    /**
     * @param name who to remind
     * @return the reminder sent
     */
    String send(String name);
}
