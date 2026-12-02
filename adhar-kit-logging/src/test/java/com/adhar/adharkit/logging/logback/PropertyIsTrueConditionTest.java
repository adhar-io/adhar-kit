package com.adhar.adharkit.logging.logback;

import ch.qos.logback.core.ContextBase;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PropertyIsTrueConditionTest {

    private static PropertyIsTrueCondition condition(String key, String value) {
        ContextBase context = new ContextBase();
        if (value != null) {
            context.putProperty(key, value);
        }
        PropertyIsTrueCondition condition = new PropertyIsTrueCondition();
        condition.setContext(context);
        // Logback's ByPropertiesConditionModelHandler always supplies the configurator's local properties.
        condition.setLocalPropertyContainer(new ContextBase());
        condition.setKey(key);
        condition.start();
        return condition;
    }

    @Test
    void trueInAnyCaseIsTrue() {
        assertThat(condition("K", "true").evaluate()).isTrue();
        assertThat(condition("K", "TRUE").evaluate()).isTrue();
        assertThat(condition("K", "True").evaluate()).isTrue();
    }

    @Test
    void anythingElseIsFalse() {
        assertThat(condition("K", "false").evaluate()).isFalse();
        assertThat(condition("K", "yes").evaluate()).isFalse();
        assertThat(condition("K", "").evaluate()).isFalse();
        assertThat(condition("K", null).evaluate()).isFalse();
    }

    @Test
    void doesNotStartWithoutAKey() {
        PropertyIsTrueCondition condition = new PropertyIsTrueCondition();
        condition.setContext(new ContextBase());
        condition.start();
        assertThat(condition.isStarted()).isFalse();
        assertThat(condition.getKey()).isNull();
    }
}
