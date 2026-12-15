package com.adhar.kit.test.temporal;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.support.TestPropertySourceUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AdharTemporalTestContextCustomizerFactoryTest {

    private final AdharTemporalTestContextCustomizerFactory factory = new AdharTemporalTestContextCustomizerFactory();

    @Test
    void aTestWithoutTheAnnotationIsLeftAlone() {
        assertThat(factory.createContextCustomizer(Plain.class, List.of())).isNull();
    }

    @Test
    void annotatedTestsShareOneContext() {
        ContextCustomizer one = factory.createContextCustomizer(Annotated.class, List.of());
        ContextCustomizer two = factory.createContextCustomizer(AlsoAnnotated.class, List.of());

        assertThat(one).isNotNull().isEqualTo(two);
        assertThat(one.hashCode()).isEqualTo(two.hashCode());
    }

    @Test
    void withoutInlinedPropertiesTheKitsComeFirst() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(
                    new MapPropertySource("application", Map.of("adhar.temporal.tls.enabled", "true")));
            factory.createContextCustomizer(Annotated.class, List.of()).customizeContext(context, null);

            assertThat(context.getEnvironment().getPropertySources().iterator().next().getName())
                    .isEqualTo(AdharTemporalTestContextCustomizerFactory.PROPERTY_SOURCE_NAME);
            assertThat(context.getEnvironment().getProperty("adhar.temporal.tls.enabled")).isEqualTo("false");
        }
    }

    @Test
    void withInlinedPropertiesTheKitsComeRightAfterThem() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                    TestPropertySourceUtils.INLINED_PROPERTIES_PROPERTY_SOURCE_NAME,
                    Map.of("adhar.temporal.tls.enabled", "true")));
            factory.createContextCustomizer(Annotated.class, List.of()).customizeContext(context, null);

            assertThat(context.getEnvironment().getProperty("adhar.temporal.tls.enabled")).isEqualTo("true");
            assertThat(context.getEnvironment().getProperty("spring.temporal.test-server.enabled")).isEqualTo("true");
        }
    }

    @Test
    void everyPlatformConnectionSettingIsSwitchedOff() {
        assertThat(AdharTemporalTestContextCustomizerFactory.PROPERTIES)
                .containsEntry("spring.temporal.test-server.enabled", "true")
                .containsEntry("spring.temporal.connection.enable-https", "false")
                .containsEntry("adhar.temporal.tls.enabled", "false")
                .containsEntry("adhar.temporal.tls.ca-file", "")
                .containsEntry("adhar.temporal.oidc.issuer", "")
                .containsEntry("adhar.temporal.oidc.token-url", "")
                .containsEntry("adhar.temporal.oidc.client-id", "")
                .containsEntry("adhar.temporal.oidc.client-secret-file", "")
                .containsEntry("adhar.temporal.search-attributes.enabled", "false");
    }

    static class Plain {
    }

    @AdharTemporalTest
    static class Annotated {
    }

    @AdharTemporalTest
    static class AlsoAnnotated {
    }
}
