package com.adhar.kit.temporal.sample;

import io.temporal.activity.ActivityInterface;

@ActivityInterface
public interface GreetingActivities {

    String compose(String name);
}
