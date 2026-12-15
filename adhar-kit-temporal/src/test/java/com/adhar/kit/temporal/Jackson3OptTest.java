package com.adhar.kit.temporal;

import com.adhar.kit.temporal.config.AdharTemporalAutoConfiguration;
import com.adhar.kit.temporal.converter.Jackson3Opt;
import io.temporal.common.converter.JacksonJsonPayloadConverter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/** Jackson 3 for payloads is opt-in: a history recorded with one converter must replay with the same one. */
class Jackson3OptTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AdharTemporalAutoConfiguration.class))
            .withPropertyValues("adhar.temporal.task-queue=q");

    @AfterEach
    void reset() {
        JacksonJsonPayloadConverter.setDefaultAsJackson3(false, false);
    }

    /** The SDK's static switch (1.41.1): set, every default JSON converter delegates to Jackson 3. */
    private static Object jackson3Delegate() throws ReflectiveOperationException {
        var field = JacksonJsonPayloadConverter.class.getDeclaredField("jackson3Delegate");
        field.setAccessible(true);
        return field.get(null);
    }

    @Test
    void offByDefault() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(Jackson3Opt.class);
            assertThat(jackson3Delegate()).isNull();
        });
    }

    @Test
    void onWhenAsked() {
        runner.withPropertyValues("adhar.temporal.jackson3=true").run(context -> {
            assertThat(context).hasSingleBean(Jackson3Opt.class);
            assertThat(jackson3Delegate()).isNotNull();
        });
    }

    @Test
    void theWholeKitCanBeTurnedOff() {
        runner.withPropertyValues("adhar.temporal.enabled=false").run(context ->
                assertThat(context).doesNotHaveBean(AdharTemporalAutoConfiguration.class));
    }

    @Test
    void aHalfConfiguredConnectionFailsTheStart() {
        runner.withPropertyValues("adhar.temporal.oidc.client-id=x").run(context ->
                assertThat(context).hasFailed().getFailure().rootCause().hasMessageContaining("go together"));
    }
}
