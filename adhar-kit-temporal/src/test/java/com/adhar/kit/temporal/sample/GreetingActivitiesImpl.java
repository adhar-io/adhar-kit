package com.adhar.kit.temporal.sample;

import io.temporal.spring.boot.ActivityImpl;
import org.springframework.stereotype.Component;

@Component
@ActivityImpl(taskQueues = "${adhar.temporal.task-queue}")
public class GreetingActivitiesImpl implements GreetingActivities {

    @Override
    public String compose(String name) {
        return "hello " + name;
    }
}
