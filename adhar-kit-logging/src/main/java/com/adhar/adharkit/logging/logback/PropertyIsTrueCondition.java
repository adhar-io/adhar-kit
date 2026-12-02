package com.adhar.adharkit.logging.logback;

import ch.qos.logback.core.boolex.PropertyConditionBase;

/**
 * Logback {@code <if>} condition that is true when a property's value is {@code "true"},
 * ignoring case.
 *
 * <p>Replaces the Janino expression {@code property("KEY").equalsIgnoreCase("true")}.
 * Logback 1.6 (Spring Boot 4.2) no longer evaluates the {@code <if condition="...">}
 * attribute at all: it logs a deprecation warning and runs neither branch, which silently
 * removed every appender from {@code logback-spring.xml}. The {@code <condition>} element
 * form below needs no Janino and also works on Logback 1.5.24+:</p>
 *
 * <pre>{@code
 * <condition class="com.adhar.adharkit.logging.logback.PropertyIsTrueCondition">
 *     <key>CONSOLE_ENABLED</key>
 * </condition>
 * <if>
 *     <then>...</then>
 * </if>
 * }</pre>
 *
 * <p>The {@code <condition>} must directly precede its {@code <if>} (not sit inside it):
 * Logback takes the branch decision from its object stack when the {@code <if>} starts.</p>
 *
 * <p>Logback's own {@code PropertyEqualityCondition} compares case-sensitively, so a
 * {@code TRUE} or {@code True} from the environment would have flipped the branch.</p>
 */
public class PropertyIsTrueCondition extends PropertyConditionBase {

    private String key;

    public String getKey() {
        return key;
    }

    public void setKey(String key) {
        this.key = key;
    }

    @Override
    public void start() {
        if (key == null || key.isBlank()) {
            addError("PropertyIsTrueCondition requires a <key>");
            return;
        }
        super.start();
    }

    @Override
    public boolean evaluate() {
        return "true".equalsIgnoreCase(property(key));
    }
}
