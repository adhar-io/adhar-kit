package com.adhar.kit.test.temporal.sample;

import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;

/** Sends nothing; returns what it would send. */
@Component
@ActivityImpl(taskQueues = "${adhar.temporal.task-queue}")
public class ReminderActivitiesImpl implements ReminderActivities {

    @Override
    public String send(String name) {
        return "reminded " + name;
    }
}
